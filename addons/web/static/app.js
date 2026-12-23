(function () {
  "use strict";
  const sdk = window.jodooSDK;
  if (!sdk) throw new Error("jodoo semantic SDK is not loaded");

  const params = new URLSearchParams(window.location.search);
  let initialUid = Number(params.get("uid")) || Number(localStorage.getItem("jodoo_uid")) || 1;
  const $ = (id) => document.getElementById(id);
  const escapeHtml = (v) => String(v == null ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  const bus = new sdk.EventBus();
  const client = new sdk.RPCClient({ uid: initialUid });
  const session = new sdk.SessionManager(client, bus);
  const actions = new sdk.ActionManager(client);
  const search = new sdk.SearchManager(bus, { uid: initialUid });
  const names = new sdk.DisplayNames(client);
  const onchangeManager = new sdk.OnchangeManager(client, { bus });
  const wasmDomain = sdk.wasmDomain;
  const services = sdk.services;
  const shell = sdk.shell;
  const theme = new sdk.Shell.Theme();
  theme.init();
  const palette = new sdk.Shell.CommandPalette({ root: $("command-palette") });
  const drawer = new sdk.Shell.Drawer({ root: $("drawer") });
  services.register("bus", () => bus);
  services.register("rpc", () => client);
  services.register("session", () => session);
  services.register("actions", () => actions);
  services.register("search", () => search);
  services.register("displayNames", () => names);
  services.register("onchange", () => onchangeManager);
  services.register("theme", () => theme);
  services.register("commandPalette", () => palette);
  services.register("drawer", () => drawer);
  services.register("wasmDomain", () => wasmDomain);
  shell.register("controlPanel", "search", (ctx) => ctx.model ? "search:" + ctx.model : "");
  shell.register("workspace", "content", (ctx) => ctx.viewType || "apps");
  shell.register("statusBar", "generation", (ctx) => "generation:" + (ctx.generation || 0));
  const state = {
    session: {}, menus: {}, apps: [], generation: 0,
    activeApp: null, tabs: [], activeTab: null, action: null,
    model: null, fields: {}, views: {}, ir: {}, viewType: "list",
    domain: [], filters: [], groupby: [], order: "", limit: 20, offset: 0,
    records: [], total: 0, groupbyField: null,
    search: search, names: names, renderToken: 0, expandedGroups: new Set(),
    calendarMonth: null
  };

  /** SDK contracts for addon components and browser shell. */
  const components = Object.create(null);
  window.jodooComponents = {
    register(tag, component) {
      if (!tag || !component || typeof component.mount !== "function")
        throw new Error("invalid client component: " + tag);
      if (tag.startsWith("__")) throw new Error("invalid client component tag");
      components[tag] = component;
      return this;
    },
    get(tag) { return components[tag] || null; }
  };

  function notify(message, level) {
    bus.emit("notify", { message: String(message), level: level || "info" });
  }
  bus.on("notify", (entry) => {
    const box = $("notifications");
    if (!box) return;
    const item = document.createElement("div");
    item.className = "toast " + entry.level;
    item.textContent = entry.message;
    box.appendChild(item);
    setTimeout(() => item.remove(), 4000);
  });
  function fail(e) { notify(e && e.message ? e.message : e, "error"); }
  bus.on("onchange:warning", (w) => {
    notify(w && (w.message || w.title) ? (w.message || w.title) : "Warning", "warn");
  });

  /** Thin compatibility facade over the SDK RPC client. */
  function noteGeneration(gen) {
    if (!gen) return;
    if (session.generation && Number(gen) !== Number(session.generation)) {
      session.generation = Number(gen);
      state.generation = session.generation;
      $("status").textContent = "UID " + session.uid + " / generation " + session.generation;
      notify("Registry generation " + session.generation + " is now active", "info");
    }
  }
  function watchGeneration(data) {
    if (data && data.generation) noteGeneration(data.generation);
    return data;
  }
  const api = (path) => client.request(path, { uid: session.uid }).then(watchGeneration);
  const post = (path, payload) => client.request(path, payload, "POST");
  const rpc = (model, method, args, kwargs) => client.request("/jsonrpc", {
    jsonrpc: "2.0", method: "call",
    params: { model: model, method: method, args: args || [], kwargs: kwargs || {}, context: session.context() }
  }, "POST");
  const dataset = {
    searchRead: (model, domain, fields, sort, limit, offset) =>
      client.request("/web/dataset/search_read", {
        model: model, domain: sdk.Domain.toRPC(sdk.Domain.parse(domain || [])),
        fields: sdk.RPCClient.list(fields), sort: sort, limit: limit,
        offset: offset, uid: session.uid
      }).then(watchGeneration),
    callKw: (model, method, args, kwargs) =>
      client.request("/web/dataset/call_kw", {
        model: model, method: method, args: args || [], kwargs: kwargs || {}, uid: session.uid
      }, "POST"),
    loadViews: (model, views) =>
      client.request("/web/dataset/load_views",
        { model: model, views: sdk.RPCClient.list(views), uid: session.uid })
        .then(watchGeneration),
    readGroup: (model, groupby, domain, aggregates) =>
      client.request("/web/dataset/read_group", {
        model: model, groupby: sdk.RPCClient.list(groupby), domain: domain || [],
        aggregates: sdk.RPCClient.list(aggregates || []), uid: session.uid
      }).then(watchGeneration)
  };
  function controller(method, path, body) { return client.controller(method, path, body); }

  window.jodoo = {
    escapeHtml, notify, api, post, rpc, dataset, controller,
    openForm, refreshRecords, renderActiveView,
    sdk, bus, actions, session, client, search, names, onchangeManager, registry: sdk.registry,
    services, shell, theme, palette, drawer, wasmDomain,
    define: sdk.define, require: sdk.require, patch: sdk.patch, unpatch: sdk.unpatch,
    get state() { return state; }
  };

  /* --- Odoo-style core modules exposed to addon scripts via define/require --- */
  sdk.define("web.shell", [], () => ({ services, shell, theme, palette, drawer }));
  sdk.define("web.wasm", [], () => wasmDomain);
  sdk.define("web.bus", [], () => bus);
  sdk.define("web.rpc", [], () => client);
  sdk.define("web.session", [], () => session);
  sdk.define("web.onchange", [], () => onchangeManager);
  sdk.define("web.actions", [], () => actions);
  sdk.define("web.registry", [], () => sdk.registry);
  sdk.define("web.fields", [], () => sdk.registry.field);
  sdk.define("web.renderers", [], () => sdk.registry.renderer);
  sdk.define("web.core", [], () => ({ bus, client, session, actions, registry: sdk.registry }));
  sdk.define("web.app", [], () => window.jodoo);

  /* --- Field widget registry (dumb presentation, smart record proxy) --- */
  const fieldRegistry = sdk.registry.field;
  fieldRegistry.add("boolean", {
    html(name, meta, value, ro) {
      const checked = value === true || value === "true" || value === 1;
      return '<input type="checkbox" name="' + escapeHtml(name) + '"' + (checked ? " checked" : "") + ro + ">";
    },
    read(el) { return el.checked; }
  });
  fieldRegistry.add("text", {
    html(name, meta, value, ro) {
      return '<textarea name="' + escapeHtml(name) + '"' + ro + ">" + escapeHtml(value) + "</textarea>";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("html", {
    html: (name, meta, value, ro) => fieldRegistry.get("text").html(name, meta, value, ro),
    read: (el) => el.value
  });
  fieldRegistry.add("selection", {
    html(name, meta, value, ro) {
      const options = (meta.selection || []).map((s) =>
        '<option value="' + escapeHtml(s[0]) + '"' + (String(value) === String(s[0]) ? " selected" : "") + ">"
        + escapeHtml(s[1] || s[0]) + "</option>").join("");
      return '<select name="' + escapeHtml(name) + '"' + ro + ">" + options + "</select>";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("integer", {
    html(name, meta, value, ro, req) {
      return '<input type="number" step="1" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  fieldRegistry.add("float", {
    html(name, meta, value, ro, req) {
      return '<input type="number" step="any" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  fieldRegistry.add("date", {
    html(name, meta, value, ro, req) {
      return '<input type="date" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(String(value == null ? "" : value).slice(0, 10)) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("datetime", {
    html(name, meta, value, ro, req) {
      return '<input type="datetime-local" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(String(value == null ? "" : value).slice(0, 16)) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });
  fieldRegistry.add("char", {
    html(name, meta, value, ro, req) {
      return '<input type="text" name="' + escapeHtml(name) + '" value="'
        + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });

  function controlHtml(name, meta, value, readonly, required) {
    const widget = fieldRegistry.get(meta.type) || fieldRegistry.get("char");
    const ro = readonly || meta.readonly ? " disabled" : "";
    const req = required || meta.required ? " required" : "";
    return widget.html(name, meta, value == null ? "" : value, ro, req);
  }
  function readControl(el, meta) {
    if (meta.type === "many2one") return el.value === "" ? null : Number(el.value);
    const widget = fieldRegistry.get(meta.type) || fieldRegistry.get("char");
    return widget.read(el);
  }

  /* --- Shell rendering --- */
  function renderApps() {
    const grid = $("apps");
    grid.innerHTML = state.apps.map((a, i) =>
      '<div class="card" data-app="' + i + '"><h3>' + escapeHtml(a.name)
      + '</h3><p>' + escapeHtml(a.summary || a.category || "") + "</p></div>").join("");
  }
  function renderNav() {
    const nav = $("nav");
    const root = state.menus.root;
    const ids = (root && root.children) || [];
    const items = ids.map((id) => state.menus[id]).filter(Boolean);
    const chosen = state.activeApp
      ? items.find((m) => String(m.id) === String(state.activeApp.menuId)) : null;
    const list = chosen ? [chosen] : items;
    let html = '<div class="group">' + escapeHtml(chosen ? chosen.name : "Applications") + "</div>";
    for (const m of list) {
      html += '<button type="button" data-menu="' + escapeHtml(m.id) + '">'
        + escapeHtml(m.name) + "</button>";
      for (const cid of m.children || []) {
        const c = state.menus[cid];
        if (c) html += '<button type="button" data-menu="' + escapeHtml(c.id)
          + '" class="sub">' + escapeHtml(c.name) + "</button>";
      }
    }
    nav.innerHTML = html;
  }
  function renderTabs() {
    const bar = $("tabs");
    bar.innerHTML = state.tabs.map((t, i) =>
      '<button type="button" class="tab' + (state.activeTab === i ? " active" : "")
      + '" data-tab="' + i + '">' + escapeHtml(t.title)
      + '<span class="close" data-close="' + i + '">x</span></button>').join("");
    bar.querySelectorAll("button[data-tab]").forEach((el) => {
      el.addEventListener("click", (e) => {
        if (e.target.dataset.close !== undefined) {
          closeTab(Number(e.target.dataset.close));
        } else {
          state.activeTab = Number(el.dataset.tab);
          renderTabs();
          state.tabs[state.activeTab].render();
        }
      });
    });
  }
  function closeTab(index) {
    if (index < 0 || index >= state.tabs.length) return;
    state.tabs.splice(index, 1);
    state.activeTab = state.tabs.length ? Math.min(index, state.tabs.length - 1) : null;
    renderTabs();
    if (state.activeTab == null) $("content").innerHTML = "";
    else state.tabs[state.activeTab].render();
  }
  function openTab(title, renderer) {
    const index = state.tabs.length;
    state.tabs.push({ title: title, render: renderer });
    state.activeTab = index;
    renderTabs();
    renderer();
    return index;
  }
  function renderViewSwitcher() {
    const bar = $("view-switcher");
    const modes = Object.keys(state.views);
    bar.innerHTML = modes.map((m) =>
      '<button type="button" class="' + (state.viewType === m ? "active" : "")
      + '" data-view="' + escapeHtml(m) + '">' + escapeHtml(m) + "</button>").join("");
    bar.querySelectorAll("button[data-view]").forEach((el) => {
      el.addEventListener("click", () => {
        state.viewType = el.dataset.view;
        renderViewSwitcher();
        renderActiveView();
      });
    });
  }
  function syncSearchState() {
    state.domain = search.domain;
    state.order = search.order;
    state.limit = search.limit;
    state.offset = search.offset;
    state.groupbyField = search.groupby;
    state.filters = search.spec.filters;
    state.groupby = search.spec.groupbys;
  }
  bus.on("search:changed", syncSearchState);

  function encodeHash() {
    const p = new URLSearchParams();
    if (state.action) p.set("action", state.action);
    if (state.model) p.set("model", state.model);
    if (state.viewType) p.set("view", state.viewType);
    const s = search.serialize();
    if (s.text) p.set("text", s.text);
    if (s.filters.length) p.set("filters", s.filters.join(","));
    if (s.groupby) p.set("groupby", s.groupby);
    if (s.groupby2) p.set("groupby2", s.groupby2);
    if (s.order) p.set("order", s.order);
    if (s.limit !== 20) p.set("limit", String(s.limit));
    if (s.offset) p.set("offset", String(s.offset));
    if (s.aggregate !== "__count") p.set("aggregate", s.aggregate);
    history.replaceState(null, "", "#" + p.toString());
  }
  function readHash() {
    return Object.fromEntries(new URLSearchParams((location.hash || "").replace(/^#/, "")));
  }
  function aggregateOptions() {
    const out = [{ value: "__count", label: "Count" }];
    for (const [name, meta] of Object.entries(state.fields)) {
      if (meta.type === "integer" || meta.type === "float")
        for (const op of ["sum", "avg"])
          out.push({ value: op + ":" + name, label: (meta.string || name) + " (" + op + ")" });
    }
    return out;
  }
  function aggregateSpec() {
    const a = search.aggregate;
    const index = a.indexOf(":");
    return index < 0 ? [] : [a.slice(index + 1) + ":" + a.slice(0, index)];
  }
  function aggregateValue(row) {
    const a = search.aggregate;
    const index = a.indexOf(":");
    return index < 0 ? row.__count : row[a.slice(index + 1) + ":" + a.slice(0, index)];
  }

  function renderSearchBar() {
    const bar = $("search-bar");
    const filters = search.spec.filters;
    const groupbys = search.spec.groupbys;
    const active = search.activeFilters;
    bar.innerHTML = '<input id="search-input" placeholder="Search..." value="'
      + escapeHtml(search.text) + '">' +
      '<button type="button" id="search-apply">Search</button>' +
      filters.map((f) =>
        '<button type="button" class="chip' + (active.includes(f.name) ? " active" : "") + '"'
        + ' data-filter="' + escapeHtml(f.name) + '">' + escapeHtml(f.string) + "</button>").join("") +
      (active.length || search.text ? '<button type="button" id="clear-search">Clear</button>' : "") +
      '<select id="group-by"><option value="">Group by</option>' +
      groupbys.map((g) =>
        '<option value="' + escapeHtml(g.name) + '"' + (search.groupby === g.name ? " selected" : "") + ">"
        + escapeHtml(g.string) + "</option>").join("") + '</select>' +
      '<select id="group-by2"><option value="">Then by</option>' +
      groupbys.map((g) =>
        '<option value="' + escapeHtml(g.name) + '"' + (search.groupby2 === g.name ? " selected" : "") + ">"
        + escapeHtml(g.string) + "</option>").join("") + '</select>' +
      '<select id="view-aggregate">' + aggregateOptions().map((o) =>
        '<option value="' + escapeHtml(o.value) + '"' + (search.aggregate === o.value ? " selected" : "") + ">"
        + escapeHtml(o.label) + "</option>").join("") + '</select>' +
      '<select id="page-size">' + [20, 50, 100].map((n) =>
        '<option value="' + n + '"' + (search.limit === n ? " selected" : "") + ">" + n + "</option>")
        .join("") + "</select>";
    const apply = () => { search.setText($("search-input").value); renderActiveView(); };
    $("search-apply").addEventListener("click", apply);
    $("search-input").addEventListener("keydown", (e) => { if (e.key === "Enter") apply(); });
    bar.querySelectorAll("button[data-filter]").forEach((el) => {
      el.addEventListener("click", () => {
        search.toggleFilter(el.dataset.filter);
        renderSearchBar();
        renderActiveView();
      });
    });
    const clear = $("clear-search");
    if (clear) clear.addEventListener("click", () => {
      search.reset(); renderSearchBar(); renderActiveView();
    });
    $("group-by").addEventListener("change", (e) => {
      search.setGroupBy(e.target.value); renderSearchBar(); renderActiveView();
    });
    $("group-by2").addEventListener("change", (e) => {
      search.setGroupBy2(e.target.value); renderSearchBar(); renderActiveView();
    });
    $("view-aggregate").addEventListener("change", (e) => {
      search.setAggregate(e.target.value); renderActiveView();
    });
    $("page-size").addEventListener("change", (e) => {
      search.setLimit(Number(e.target.value)); renderActiveView();
    });
  }

  /* --- Action and workspace orchestration --- */
  actions.setDispatcher((act, index) => {
    if (!act) { closeTab(state.tabs.length - 1); return; }
    switch (act.type) {
      case "ir.actions.act_window":
        state.action = act.xmlid || (act.id ? String(act.id) : null);
        openTab(act.name || act.res_model,
          () => openView(act.res_model, act.view_mode || "list,form,search",
            typeof act.domain === "string" ? sdk.Domain.parseString(act.domain) : (act.domain || []),
            { resId: act.res_id }));
        break;
      case "ir.actions.act_url":
        notify("URL action: " + (act.url || ""), "info");
        break;
      case "ir.actions.client": {
        const comp = components[act.tag];
        if (comp) openTab(act.name || act.tag, () => comp.mount($("content"), act, window.jodoo));
        else notify("Client action: " + (act.tag || act.name || ""), "info");
        break;
      }
      case "ir.actions.server":
        notify("Server action returned a result", "info");
        break;
      case "ir.actions.report":
        notify("Report: " + (act.report_name || act.name || ""), "info");
        break;
      default:
        notify("Unsupported action: " + act.type, "warn");
    }
  });

  function selectApp(app) {
    state.activeApp = app;
    $("apps").hidden = true;
    $("crumb").textContent = app.name;
    renderNav();
    const menuId = app.menuId;
    const menus = state.menus;
    const root = (menus.root && menus.root.children) || [];
    for (const id of root) {
      const m = menus[id];
      if (!m || String(m.id) !== String(menuId)) continue;
      if (m.action_model && m.action_id) { openMenu(m); break; }
      for (const cid of m.children || []) {
        const child = menus[cid];
        if (child && child.action_model && child.action_id) { openMenu(child); break; }
      }
    }
  }
  function openMenu(menu) {
    if (!menu || !menu.action_model || !menu.action_id) return;
    $("crumb").textContent = menu.name;
    state.action = null;
    client.request("/web/action/load", {
      action_model: menu.action_model, action_id: menu.action_id, uid: session.uid
    }).then((act) => actions.doAction(act)).catch(fail);
  }
  function loadAction(xmlid) {
    state.action = xmlid;
    actions.loadAction({ xmlid: xmlid, uid: session.uid })
      .then((act) => actions.doAction(act)).catch(fail);
  }
  function openView(model, modes, domain, options) {
    const opt = options || {};
    state.model = model;
    state.domain = domain || [];
    state.expandedGroups.clear();
    const token = ++state.renderToken;
    $("content").innerHTML = sdk.Shell.Skeleton.html(4);
    const requested = String(modes || "list,form,search").split(",").map((m) => m.trim()).filter(Boolean);
    dataset.loadViews(model, requested).then((data) => {
      if (token !== state.renderToken) return;
      const rawViews = data.views || {};
      state.views = Object.create(null);
      for (const [mode, desc] of Object.entries(rawViews))
        if (desc && typeof desc.arch === "string" && desc.arch.trim()) state.views[mode] = desc;
      state.fields = data.fields || {};
      state.ir = Object.create(null);
      for (const mode of Object.keys(state.views)) {
        const descriptor = state.views[mode];
        const compiled = sdk.ArchCompiler.compile(descriptor && descriptor.arch,
          descriptor && descriptor.ir);
        if (compiled) state.ir[mode] = compiled;
      }
      search.setSearchIR(state.ir.search || null);
      if (opt.hash) search.restore(opt.hash);
      else search.reset();
      const keys = Object.keys(state.views);
      state.viewType = opt.hash && opt.hash.view && keys.includes(opt.hash.view)
        ? opt.hash.view
        : (opt.resId ? "form" : (keys.includes("list") ? "list" : keys[0]));
      $("crumb").textContent = model;
      renderViewSwitcher();
      renderSearchBar();
      if (opt.resId) openForm(model, opt.resId);
      else renderActiveView();
    }).catch(fail);
  }
  function renderActiveView() {
    if (!state.model) return;
    const token = ++state.renderToken;
    syncSearchState();
    encodeHash();
    const renderer = sdk.registry.renderer.get(state.viewType) || sdk.registry.renderer.get("list");
    if (typeof renderer === "function") renderer(state, token);
    else renderer.render(state, token);
  }
  function fieldLabel(name) {
    const meta = state.fields[name] || {};
    return meta.string || name;
  }
  function visibleFieldNames() {
    return Object.keys(state.fields).filter((k) => k !== "id");
  }
  function irFieldNames(viewType) {
    const ir = state.ir[viewType];
    if (!ir) return null;
    const names = sdk.ArchCompiler.fields(ir).filter((n) => n !== "id" && state.fields[n]);
    return names.length ? Array.from(new Set(names)) : null;
  }
  function modifierEnv(record) {
    return { uid: session.uid, active_id: record ? record.id : null, model: state.model };
  }
  function visibleButtons(viewType, record) {
    const buttons = sdk.ArchCompiler.buttons(state.ir[viewType], viewType);
    return buttons.filter((b) => !b.modifiers
      || !sdk.Modifier.evaluate(b.modifiers, record || {}, modifierEnv(record || null)).invisible);
  }
  function buttonHtml(btn, id) {
    const ids = id === undefined ? null : (id == null ? "[]" : "[" + Number(id) + "]");
    return '<button type="button" class="object-button ' + escapeHtml(btn.cls) + '"'
      + ' data-object-button="' + escapeHtml(btn.name) + '"'
      + (ids === null ? "" : ' data-ids="' + escapeHtml(ids) + '"')
      + ">" + escapeHtml(btn.string) + "</button>";
  }
  function selectedIds(container) {
    return Array.from(container.querySelectorAll("input[data-id]:checked"))
      .map((el) => Number(el.dataset.id));
  }
  function bindObjectButtons(container, closeModal, batchIds) {
    container.querySelectorAll("button[data-object-button]").forEach((el) => {
      el.addEventListener("click", (e) => {
        e.stopPropagation();
        const ids = el.hasAttribute("data-ids")
          ? JSON.parse(el.dataset.ids || "[]") : (batchIds || []);
        const name = el.dataset.objectButton;
        dataset.callKw(state.model, name, [ids], { context: search.context }).then(() => {
          if (closeModal) closeModal.hidden = true;
          notify(name + " executed", "ok");
          renderActiveView();
        }).catch(fail);
      });
    });
  }
  function activeDomain() {
    return sdk.Domain.toRPC(sdk.Domain.parse(state.domain || []));
  }
  function refreshRecords(token) {
    const cols = irFieldNames(state.viewType) || visibleFieldNames().slice(0, 8);
    return dataset.searchRead(state.model, activeDomain(), cols,
      state.order, state.limit, state.offset).then((data) => {
      if (token !== undefined && token !== state.renderToken) return null;
      state.records = data.records || [];
      state.total = data.total || 0;
      const relational = new Map();
      for (const [name, meta] of Object.entries(state.fields)) {
        if (meta.type !== "many2one" || !meta.comodel) continue;
        for (const row of state.records) {
          const id = Number(row[name]);
          if (!Number.isSafeInteger(id) || id <= 0) continue;
          if (!relational.has(meta.comodel)) relational.set(meta.comodel, []);
          relational.get(meta.comodel).push(id);
        }
      }
      const jobs = [];
      for (const [model, ids] of relational.entries())
        jobs.push(names.load(model, ids).catch(() => null));
      return Promise.all(jobs).then(() => token === undefined || token === state.renderToken ? data : null);
    });
  }

  /* --- View renderers registered in the framework-free renderer registry --- */
  const rendererRegistry = sdk.registry.renderer;
  const addRenderer = (name, render) => rendererRegistry.add(name, { render });
  addRenderer("list", (s, token) => {
    const groups = search.groupby ? [search.groupby].concat(search.groupby2 ? [search.groupby2] : []) : [];
    if (groups.length) {
      dataset.readGroup(s.model, groups, activeDomain(), aggregateSpec()).then((d) => {
        if (token !== state.renderToken) return;
        const rows = d.groups || [];
        const head = groups.map((g) => "<th>" + escapeHtml(fieldLabel(g)) + "</th>").join("");
        const label = search.aggregate === "__count" ? "Count" : search.aggregate;
        let html = '<div class="toolbar"><button type="button" class="primary" id="new-record">New</button>'
          + '<span class="pager">' + rows.length + " group(s)</span>"
          + '<button type="button" id="clear-groups">Ungroup</button></div>'
          + "<table><thead><tr>" + head + "<th>" + escapeHtml(label) + "</th><th></th></tr></thead><tbody>";
        for (const r of rows) {
          const key = groups.map((g) => names.format(s.model, r[g], state.fields[g])).join(" / ");
          const expanded = state.expandedGroups.has(key);
          html += '<tr class="group-row">' + groups.map((g) =>
            "<td>" + escapeHtml(names.format(s.model, r[g], state.fields[g])) + "</td>").join("")
            + "<td>" + escapeHtml(aggregateValue(r)) + "</td>"
            + '<td><button type="button" data-expand="' + escapeHtml(key) + '">'
            + (expanded ? "Hide" : "Show") + "</button></td></tr>";
          if (expanded)
            html += '<tr class="group-items" data-domain="' + escapeHtml(JSON.stringify(r.__domain || []))
              + '"><td colspan="' + (groups.length + 2) + '">Loading...</td></tr>';
        }
        html += "</tbody></table>";
        $("content").innerHTML = html;
        $("new-record").addEventListener("click", () => openForm(s.model, null));
        $("clear-groups").addEventListener("click", () => {
          search.setGroupBy(null); search.setGroupBy2(null); renderActiveView();
        });
        $("content").querySelectorAll("button[data-expand]").forEach((el) => {
          el.addEventListener("click", () => {
            const key = el.dataset.expand;
            if (state.expandedGroups.has(key)) state.expandedGroups.delete(key);
            else state.expandedGroups.add(key);
            renderActiveView();
          });
        });
        $("content").querySelectorAll("tr.group-items").forEach((el) => {
          const domain = JSON.parse(el.dataset.domain || "[]");
          dataset.searchRead(s.model, domain,
            irFieldNames("list") || visibleFieldNames().slice(0, 8), "", 50, 0).then((data) => {
            if (token !== state.renderToken) return;
            el.innerHTML = '<td colspan="' + (groups.length + 2) + '"><table class="inner-table"><tbody>'
              + (data.records || []).map((rec) => "<tr><td>" + escapeHtml(rec.name || "#" + rec.id)
                + '</td><td><button type="button" data-edit="' + escapeHtml(rec.id) + '">Edit</button></td></tr>').join("")
              + "</tbody></table></td>";
            el.querySelectorAll("button[data-edit]").forEach((b) =>
              b.addEventListener("click", () => openForm(s.model, Number(b.dataset.edit))));
          }).catch(fail);
        });
      }).catch(fail);
      return;
    }
    refreshRecords(token).then((data) => {
      if (!data) return;
      const cols = irFieldNames("list") || visibleFieldNames().slice(0, 8);
      const arrow = (c) => s.order === c ? " ▲"
        : s.order === c + " desc" ? " ▼" : "";
      const head = cols.map((c) =>
        '<th data-sort="' + escapeHtml(c) + '">' + escapeHtml(fieldLabel(c)) + arrow(c) + "</th>").join("");
      const body = s.records.length ? s.records.map((r) => "<tr>" +
        '<td><input type="checkbox" data-id="' + escapeHtml(r.id) + '"></td>' +
        cols.map((c) => "<td>" + escapeHtml(names.format(s.model, r[c], state.fields[c])) + "</td>").join("") +
        '<td><button type="button" data-detail="' + escapeHtml(r.id) + '">Details</button>'
        + '<button type="button" data-edit="' + escapeHtml(r.id) + '">Edit</button>'
        + visibleButtons("list", r).map((b) => buttonHtml(b, r.id)).join("") + "</td></tr>").join("")
        : '<tr><td colspan="' + (cols.length + 2) + '">'
          + sdk.Shell.EmptyState.html("No records", "Adjust search filters or create a new record.")
          + "</td></tr>";
      const from = s.total ? s.offset + 1 : 0;
      const to = s.offset + s.records.length;
      $("content").innerHTML = '<div class="toolbar">' +
        '<button type="button" class="primary" id="new-record">New</button>' +
        visibleButtons("list", null).map((b) => buttonHtml(b, undefined)).join("") +
        '<button type="button" id="delete-selected">Delete Selected</button>' +
        '<span class="pager">' + from + "-" + to + " / " + s.total + "</span>" +
        '<button type="button" id="page-prev">Prev</button>' +
        '<button type="button" id="page-next">Next</button></div>' +
        "<table><thead><tr><th><input type=\"checkbox\" id=\"select-all\"></th>" +
        head + "<th></th></tr></thead><tbody>" + body + "</tbody></table>";
      bindObjectButtons($("content"), null, selectedIds($("content")));
      $("content").querySelectorAll("button[data-detail]").forEach((el) => {
        el.addEventListener("click", () => {
          const rec = s.records.find((r) => String(r.id) === el.dataset.detail);
          if (!rec) return;
          const rows = cols.map((c) => "<p><strong>" + escapeHtml(fieldLabel(c)) + ":</strong> "
            + escapeHtml(names.format(s.model, rec[c], state.fields[c])) + "</p>").join("");
          drawer.open(rec.name || "#" + rec.id, rows);
        });
      });
      $("new-record").addEventListener("click", () => openForm(s.model, null));
      $("select-all").addEventListener("change", (e) => {
        $("content").querySelectorAll("input[data-id]").forEach((el) => { el.checked = e.target.checked; });
      });
      $("delete-selected").addEventListener("click", () => {
        const ids = selectedIds($("content"));
        if (!ids.length) return notify("No records selected", "warn");
        dataset.callKw(s.model, "unlink", [ids], {}).then(() => {
          notify("Deleted " + ids.length + " record(s)", "ok");
          renderActiveView();
        }).catch(fail);
      });
      $("page-prev").addEventListener("click", () => {
        search.setOffset(Math.max(0, s.offset - s.limit)); renderActiveView();
      });
      $("page-next").addEventListener("click", () => {
        if (s.offset + s.limit < s.total) search.setOffset(s.offset + s.limit);
        renderActiveView();
      });
      $("content").querySelectorAll("th[data-sort]").forEach((el) => {
        el.addEventListener("click", () => {
          const c = el.dataset.sort;
          search.setOrder(s.order === c ? c + " desc" : (s.order === c + " desc" ? "" : c));
          renderActiveView();
        });
      });
      $("content").querySelectorAll("button[data-edit]").forEach((el) => {
        el.addEventListener("click", () => openForm(s.model, Number(el.dataset.edit)));
      });
    }).catch(fail);
  });

  function formControl(spec, meta, value, readonly, required) {
    const ro = readonly ? " disabled" : "";
    const req = required ? " required" : "";
    const placeholder = spec.placeholder
      ? ' placeholder="' + escapeHtml(spec.placeholder) + '"' : "";
    if (meta.type === "many2one")
      return '<select name="' + escapeHtml(spec.name) + '" data-relational="'
        + escapeHtml(meta.comodel || "") + '"' + ro + req + '><option value="">None</option></select>';
    return controlHtml(spec.name, meta, value, ro, req).replace("<input", "<input" + placeholder);
  }
  function formFieldHtml(spec, record, id) {
    const meta = state.fields[spec.name] || {};
    const mods = sdk.Modifier.evaluate(spec.modifiers, record, modifierEnv(record));
    const readonly = mods.readonly || spec.readonly || (meta.readonly && !id);
    const required = mods.required || spec.required;
    const invisible = mods.invisible || spec.invisible;
    return '<div class="field' + (invisible ? " is-hidden" : "") + '" data-field-wrap="'
      + escapeHtml(spec.name) + '"><label>' + escapeHtml(spec.string || fieldLabel(spec.name))
      + (required ? " *" : "") + "</label>"
      + formControl(spec, meta, record.get(spec.name), readonly, required) + "</div>";
  }
  function refreshFormModifiers(modal, record, layout) {
    for (const spec of layout.fields) {
      const wrap = modal.querySelector('[data-field-wrap="' + spec.name + '"]');
      if (!wrap) continue;
      const meta = state.fields[spec.name] || {};
      const mods = sdk.Modifier.evaluate(spec.modifiers, record, modifierEnv(record));
      wrap.classList.toggle("is-hidden", !!(mods.invisible || spec.invisible));
      const el = wrap.querySelector("[name]");
      if (el) {
        el.disabled = !!(mods.readonly || spec.readonly || (meta.readonly && !record.id));
        el.required = !!(mods.required || spec.required) && !el.disabled;
      }
    }
    const bar = modal.querySelector(".actions");
    if (bar) {
      bar.querySelectorAll("button[data-object-button]").forEach((b) => b.remove());
      const anchor = bar.firstChild;
      for (const b of visibleButtons("form", record)) {
        const holder = document.createElement("div");
        holder.innerHTML = buttonHtml(b, record.id);
        bar.insertBefore(holder.firstChild, anchor);
      }
      bindObjectButtons(bar, modal);
    }
  }
  function syncFormControls(modal, record) {
    modal.querySelectorAll("[name]").forEach((el) => {
      const value = record.get(el.name);
      if (el.type === "checkbox") el.checked = value === true || value === "true" || value === 1;
      else if (el.tagName === "SELECT" || el.tagName === "INPUT" || el.tagName === "TEXTAREA")
        el.value = value == null ? "" : String(value);
    });
  }
  function loadRelationalOptions(modal, record, clientRef) {
    return Array.from(modal.querySelectorAll("select[data-relational]")).map((el) => {
      const comodel = el.dataset.relational;
      if (!comodel) return Promise.resolve();
      return dataset.searchRead(comodel, [], [], "", 100, 0).then((d) => {
        const rows = d.records || [];
        const current = record.get(el.name);
        const option = (v, label) => '<option value="' + escapeHtml(v) + '"'
          + (String(current) === String(v) ? " selected" : "") + ">" + escapeHtml(label) + "</option>";
        el.innerHTML = '<option value="">None</option>' + rows.map((r) =>
          option(r.id, r.display_name || r.name || "#" + r.id)).join("")
          + (current && !rows.some((r) => String(r.id) === String(current))
            ? option(current, "#" + current) : "");
      }).catch(() => null);
    });
  }

  function openForm(model, id) {
    const layout = sdk.ArchCompiler.layout(state.ir.form, "form");
    const fields = layout.fields.length ? layout.fields.map((f) => f.name) : visibleFieldNames();
    const before = id
      ? dataset.searchRead(model, [["id", "=", id]], fields, "", 1, 0)
          .then((d) => (d.records || [])[0] || {})
      : Promise.resolve({});
    before.then((row) => {
      const record = new sdk.RecordProxy(model, row, client);
      const form = layout.groups.map((group) =>
        '<div class="form-group">' + (group.label
          ? '<h4 class="group-label">' + escapeHtml(group.label) + "</h4>" : "")
        + group.fields.map((spec) => formFieldHtml(spec, record, id)).join("") + "</div>").join("");
      const modal = $("modal");
      modal.innerHTML = '<div class="panel"><h3>' + (id ? "Edit " : "New ")
        + escapeHtml(model) + "</h3>" + form + '<div class="actions">' +
        (id ? '<button type="button" id="delete-record">Delete</button>' : "") +
        '<button type="button" id="cancel-record">Cancel</button>' +
        '<button type="button" class="primary" id="save-record">Save</button></div></div>';
      modal.hidden = false;
      bindObjectButtons(modal, modal);
      refreshFormModifiers(modal, record, layout);
      const onchangeSpec = Object.create(null);
      for (const f of layout.fields) if (f.onChange) onchangeSpec[f.name] = f.onChange;
      onchangeManager.setSpec(onchangeSpec);
      record.registerOnchange(layout.fields.map((f) => f.name), (rec, field) => {
        refreshFormModifiers(modal, record, layout);
        return onchangeManager.run(rec, field, onchangeSpec).then((result) => {
          if (!result) return null;
          syncFormControls(modal, record);
          refreshFormModifiers(modal, record, layout);
          return result;
        }).catch(fail);
      });
      modal.querySelectorAll("[name]").forEach((el) => {
        const event = el.type === "checkbox" || el.tagName === "SELECT" ? "change" : "input";
        el.addEventListener(event, () => record.set(el.name, readControl(el, state.fields[el.name] || {})));
      });
      Promise.all(loadRelationalOptions(modal, record, client))
        .then(() => refreshFormModifiers(modal, record, layout));
      const cancel = () => { modal.hidden = true; };
      $("cancel-record").addEventListener("click", cancel);
      modal.onkeydown = (e) => {
        if ((e.ctrlKey || e.metaKey) && e.key === "s") { e.preventDefault(); $("save-record").click(); }
        else if (e.key === "Escape") cancel();
      };
      const save = () => {
        modal.querySelectorAll("[name]").forEach((el) =>
          record.set(el.name, readControl(el, state.fields[el.name] || {})));
        for (const spec of layout.fields) {
          const wrap = modal.querySelector('[data-field-wrap="' + spec.name + '"]');
          if (!wrap || wrap.classList.contains("is-hidden")) continue;
          const el = wrap.querySelector("[name]");
          const v = record.get(spec.name);
          if (el && el.required && !el.disabled && (v === null || v === undefined || v === "" || v === false))
            return notify((spec.string || fieldLabel(spec.name)) + " is required", "warn");
        }
        record.save(session.context()).then(() => {
          modal.hidden = true;
          notify(id ? "Saved" : "Created", "ok");
          renderActiveView();
        }).catch(fail);
      };
      $("save-record").addEventListener("click", save);
      if (id) $("delete-record").addEventListener("click", () => {
        dataset.callKw(model, "unlink", [[id]], {}).then(() => {
          modal.hidden = true;
          notify("Deleted", "ok");
          renderActiveView();
        }).catch(fail);
      });
    }).catch(fail);
  }

  addRenderer("form", (s, token) => {
    dataset.searchRead(s.model, activeDomain(), visibleFieldNames(), "", 1, 0)
      .then((d) => {
        if (token !== state.renderToken) return;
        openForm(s.model, (d.records || [])[0] ? d.records[0].id : null);
      })
      .catch(fail);
  });

  function kanbanGroups() {
    const candidates = Object.keys(state.fields).filter((c) => {
      const t = state.fields[c].type;
      return t === "selection" || t === "many2one" || t === "boolean";
    });
    return search.groupby || candidates[0] || "id";
  }
  function groupLabel(model, field, value) {
    return value == null || value === "" ? "None" : names.format(model, value, state.fields[field]);
  }
  function chartGroups() {
    const primary = search.groupby || kanbanGroups();
    return [primary].concat(search.groupby2 && search.groupby2 !== primary ? [search.groupby2] : []);
  }
  addRenderer("kanban", (s, token) => {
    refreshRecords(token).then((data) => {
      if (!data) return;
      const group = kanbanGroups();
      const buckets = new Map();
      for (const r of s.records) {
        const key = groupLabel(s.model, group, r[group]);
        if (!buckets.has(key)) buckets.set(key, []);
        buckets.get(key).push(r);
      }
      let html = '<div class="kanban">';
      for (const [key, rows] of buckets.entries()) {
        html += '<div class="kanban-col"><h4>' + escapeHtml(key) + "</h4>";
        for (const r of rows) {
          const rec = new sdk.RecordProxy(s.model, r, client);
          const cardFields = irFieldNames("kanban") || [];
          html += '<div class="kanban-card" data-id="' + escapeHtml(r.id) + '"><strong>'
            + escapeHtml(rec.get("display_name") || "#" + r.id) + "</strong>"
            + cardFields.filter((f) => f !== "id" && f !== "name").map((f) =>
              '<div class="card-meta">' + escapeHtml(fieldLabel(f)) + ": "
              + escapeHtml(names.format(s.model, r[f], state.fields[f])) + "</div>").join("")
            + '<div class="card-actions">' + visibleButtons("kanban", rec)
              .map((b) => buttonHtml(b, r.id)).join("") + "</div></div>";
        }
        html += "</div>";
      }
      html += "</div>";
      $("content").innerHTML = html;
      bindObjectButtons($("content"));
      $("content").querySelectorAll(".kanban-card").forEach((el) => {
        el.addEventListener("click", () => openForm(s.model, Number(el.dataset.id)));
      });
    }).catch(fail);
  });

  addRenderer("graph", (s, token) => {
    const groups = chartGroups();
    dataset.readGroup(s.model, groups, activeDomain(), aggregateSpec()).then((d) => {
      if (token !== state.renderToken) return;
      const rows = d.groups || [];
      const max = Math.max(1, ...rows.map((r) => Number(aggregateValue(r)) || 0));
      const label = search.aggregate === "__count" ? "Count" : search.aggregate;
      let svg = '<svg viewBox="0 0 640 260" class="chart" role="img" aria-label="Bar chart">';
      svg += '<rect x="0" y="0" width="640" height="260" fill="#FFFFFF"/>';
      const width = rows.length ? Math.floor(560 / rows.length) : 560;
      rows.forEach((r, i) => {
        const value = Number(aggregateValue(r)) || 0;
        const h = Math.round((value / max) * 180);
        const key = groups.map((g) => groupLabel(s.model, g, r[g])).join(" / ");
        svg += '<rect x="' + (40 + i * width + 6) + '" y="' + (210 - h)
          + '" width="' + Math.max(8, width - 12) + '" height="' + h + '" fill="#2563EB"/>';
        svg += '<text x="' + (40 + i * width + 8) + '" y="235" font-size="11">'
          + escapeHtml(key.slice(0, 12)) + "</text>";
      });
      svg += "</svg>";
      $("content").innerHTML = "<h3>Graph by " + escapeHtml(groups.map((g) => fieldLabel(g)).join(" / "))
        + " (" + escapeHtml(label) + ")</h3>" + svg;
    }).catch(fail);
  });

  addRenderer("pivot", (s, token) => {
    const groups = chartGroups();
    dataset.readGroup(s.model, groups, activeDomain(), aggregateSpec()).then((d) => {
      if (token !== state.renderToken) return;
      const rows = d.groups || [];
      const label = search.aggregate === "__count" ? "Count" : search.aggregate;
      const body = rows.map((r) => "<tr>" + groups.map((g) =>
        "<td>" + escapeHtml(groupLabel(s.model, g, r[g])) + "</td>").join("")
        + "<td>" + escapeHtml(aggregateValue(r)) + "</td></tr>").join("");
      $("content").innerHTML = "<h3>Pivot by " + escapeHtml(groups.map((g) => fieldLabel(g)).join(" / "))
        + '</h3><table><thead><tr>' + groups.map((g) =>
          "<th>" + escapeHtml(fieldLabel(g)) + "</th>").join("")
        + "<th>" + escapeHtml(label) + "</th></tr></thead><tbody>" + body + "</tbody></table>";
    }).catch(fail);
  });

  addRenderer("calendar", (s, token) => {
    const dateField = Object.keys(state.fields).find((c) => {
      const t = state.fields[c].type; return t === "date" || t === "datetime";
    });
    if (!dateField) return notify("No date field for calendar view", "warn");
    refreshRecords(token).then((data) => {
      if (!data) return;
      const month = state.calendarMonth || new Date();
      const year = month.getFullYear(), mo = month.getMonth();
      const byDay = new Map();
      for (const r of s.records) {
        const day = String(r[dateField] || "").slice(0, 10);
        if (!day) continue;
        if (!byDay.has(day)) byDay.set(day, []);
        byDay.get(day).push(r.name || "#" + r.id);
      }
      const pad = (n) => (n < 10 ? "0" : "") + n;
      const prefix = year + "-" + pad(mo + 1) + "-";
      const days = new Date(year, mo + 1, 0).getDate();
      let html = '<div class="toolbar"><button type="button" id="cal-prev">Prev</button>'
        + '<span class="pager">' + year + "-" + pad(mo + 1) + "</span>"
        + '<button type="button" id="cal-next">Next</button></div><div class="calendar">';
      for (let d = 1; d <= days; d++) {
        const key = prefix + pad(d);
        html += '<div class="day"><span>' + d + "</span>" +
          (byDay.get(key) || []).map((n) => "<p>" + escapeHtml(n) + "</p>").join("") +
          "</div>";
      }
      html += "</div>";
      $("content").innerHTML = "<h3>Calendar (" + escapeHtml(dateField) + ")</h3>" + html;
      $("cal-prev").addEventListener("click", () => {
        state.calendarMonth = new Date(year, mo - 1, 1); renderActiveView();
      });
      $("cal-next").addEventListener("click", () => {
        state.calendarMonth = new Date(year, mo + 1, 1); renderActiveView();
      });
    }).catch(fail);
  });

  addRenderer("dashboard", (s, token) => {
    dataset.searchRead(s.model, activeDomain(), visibleFieldNames().slice(0, 4), "", 5, 0).then((d) => {
      if (token !== state.renderToken) return;
      $("content").innerHTML = '<div class="apps">' +
        '<div class="card"><h3>' + escapeHtml(s.model) + "</h3><p>" +
        escapeHtml(d.total) + " records</p></div>" +
        (d.records || []).map((r) => '<div class="card"><h3>' +
          escapeHtml(r.name || "#" + r.id) + "</h3></div>").join("") + "</div>";
    }).catch(fail);
  });

  /** Loads CSS and JS assets declared by installed addons in install order. */
  function loadAssets(assets) {
    const list = assets || [];
    for (const a of list) {
      if (a.kind !== "css") continue;
      const link = document.createElement("link");
      link.rel = "stylesheet";
      link.href = a.path;
      document.head.appendChild(link);
    }
    return list.filter((a) => a.kind === "js").reduce((chain, a) =>
      chain.then(() => new Promise((resolve, reject) => {
        const script = document.createElement("script");
        script.src = a.path;
        script.onload = resolve;
        script.onerror = () => reject(new Error("cannot load addon asset: " + a.path));
        document.body.appendChild(script);
      })), Promise.resolve());
  }

  function applyHash() {
    const h = readHash();
    if (!h.model) return false;
    state.action = h.action || null;
    openTab(h.action || h.model, () => openView(h.model,
      "list,form,search,kanban,graph,pivot,calendar,dashboard", [], { hash: h }));
    return true;
  }

  let hydrated = false;
  function readHydration() {
    try {
      const el = document.getElementById("jodoo-hydration");
      if (!el) return null;
      const parsed = JSON.parse(el.textContent || "null");
      return parsed && parsed.ssr ? parsed : null;
    } catch (e) { return null; }
  }

  function bindHydratedDom() {
    const root = $("content");
    if (!root || root.dataset.ssr !== "1") return;
    root.querySelectorAll("button[data-detail]").forEach((el) => {
      el.addEventListener("click", () => {
        const rec = state.records.find((r) => String(r.id) === el.dataset.detail);
        if (!rec) return;
        const cols = Object.keys(state.fields).filter((k) => k !== "id"
          && state.records.some((r) => r[k] !== undefined));
        const rows = cols.map((k) => "<p><strong>" + escapeHtml(state.fields[k].string || k)
          + ":</strong> " + escapeHtml(rec[k] == null ? "" : String(rec[k])) + "</p>").join("");
        drawer.open(rec.name || "#" + rec.id, rows);
      });
    });
    root.querySelectorAll("button[data-edit]").forEach((el) =>
      el.addEventListener("click", () => openForm(state.model, Number(el.dataset.edit))));
    const newBtn = root.querySelector("#new-record");
    if (newBtn) newBtn.addEventListener("click", () => openForm(state.model, null));
    root.querySelectorAll("th[data-sort]").forEach((el) =>
      el.addEventListener("click", () => {
        const col = el.dataset.sort;
        state.order = state.order === col ? col + " desc" : col;
        renderActiveView();
      }));
    bindObjectButtons(root, null, selectedIds(root));
  }

  function hydrate(payload) {
    state.session = payload.session || { uid: payload.uid, generation: payload.generation };
    state.menus = payload.menus || {};
    state.apps = payload.apps || [];
    state.generation = Number(payload.generation) || 0;
    session.generation = state.generation;
    $("status").textContent = "UID " + session.uid + " / generation " + state.generation;
    if (payload.model) {
      state.model = payload.model;
      state.viewType = payload.viewType || "list";
      state.fields = payload.fields || {};
      state.records = payload.records || [];
      state.total = Number(payload.total) || 0;
      state.views = payload.views || {};
      state.ir = Object.create(null);
      for (const mode of Object.keys(state.views)) {
        const descriptor = state.views[mode];
        const compiled = sdk.ArchCompiler.compile(descriptor && descriptor.arch,
          descriptor && descriptor.ir);
        if (compiled) state.ir[mode] = compiled;
      }
      if (state.ir.search) search.setSearchIR(state.ir.search);
      $("crumb").textContent = state.model;
    }
    return loadAssets(payload.assets || []).then(() => {
      renderTabs();
      registerShellCommands();
      bindHydratedDom();
      bus.emit("shell:ready", state);
    });
  }

  function boot() {
    $("uid").value = String(session.uid);
    search.uid = session.uid;
    wasmDomain.load("/web/wasm/domain.wasm");
    const payload = hydrated ? null : readHydration();
    if (payload) {
      hydrated = true;
      hydrate(payload).catch(fail);
      return;
    }
    Promise.all([
      client.request("/web/session", { uid: session.uid }),
      client.request("/web/bootstrap", { uid: session.uid })
    ]).then(([sess, bootData]) => {
      state.session = sess;
      state.menus = bootData.menus || {};
      state.apps = bootData.apps || [];
      state.generation = bootData.generation || sess.generation || 0;
      session.generation = state.generation;
      $("status").textContent = "UID " + session.uid + " / generation " + state.generation;
      return loadAssets(bootData.assets).then(() => {
        renderApps();
        renderNav();
        renderTabs();
        registerShellCommands();
        bus.emit("shell:ready", state);
        applyHash();
      });
    }).catch(fail);
  }

  function showApps() {
    state.activeApp = null;
    state.action = null;
    $("apps").hidden = false;
    $("crumb").textContent = "Applications";
    renderNav();
    history.replaceState(null, "", location.pathname + location.search);
  }
  function registerShellCommands() {
    palette.register({ id: "shell:apps", title: "Browse applications", category: "Shell",
      keywords: ["home", "apps"], run: showApps });
    palette.register({ id: "shell:theme", title: "Toggle color theme", category: "Settings",
      keywords: ["dark", "light"], run: () => theme.toggle() });
    for (const app of state.apps)
      palette.register({ id: "app:" + app.name, title: app.name, category: "Applications",
        keywords: [app.summary || "", app.category || ""], run: () => selectApp(app) });
    const ids = (state.menus.root && state.menus.root.children) || [];
    for (const id of ids) {
      const menu = state.menus[id];
      if (!menu || !menu.action_model || !menu.action_id) continue;
      palette.register({ id: "menu:" + id, title: menu.name, category: "Menus",
        keywords: [menu.name], run: () => openMenu(menu) });
    }
  }

  $("apps-toggle").addEventListener("click", () => {
    $("sidebar").classList.toggle("open");
    showApps();
  });
  $("apps").addEventListener("click", (e) => {
    const card = e.target.closest(".card[data-app]");
    if (card) selectApp(state.apps[Number(card.dataset.app)]);
  });
  $("nav").addEventListener("click", (e) => {
    const btn = e.target.closest("button[data-menu]");
    if (btn) openMenu(state.menus[btn.dataset.menu]);
  });
  $("command-open").addEventListener("click", () => palette.open());
  $("theme-toggle").addEventListener("click", () => theme.toggle());
  $("command-palette").addEventListener("click", (e) => {
    if (e.target === $("command-palette")) return palette.close();
    const item = e.target.closest("[data-command]");
    if (item) palette.execute(item.dataset.command);
  });
  $("command-palette").addEventListener("input", (e) => {
    if (e.target.classList.contains("palette-input")) palette.search(e.target.value);
  });
  $("drawer").addEventListener("click", (e) => {
    if (e.target === $("drawer") || e.target.classList.contains("drawer-close"))
      drawer.close();
  });
  $("uid").addEventListener("change", (e) => {
    session.setUid(e.target.value).then(() => {
      search.uid = session.uid;
      names.clear();
      showApps();
      boot();
    }).catch(fail);
  });
  window.addEventListener("hashchange", applyHash);
  document.addEventListener("keydown", (e) => {
    if ((e.ctrlKey || e.metaKey) && e.key === "k") {
      e.preventDefault();
      palette.toggle();
    } else if (e.key === "Escape") {
      palette.close();
      drawer.close();
      $("sidebar").classList.remove("open");
    } else if (palette.isOpen() && (e.key === "ArrowDown" || e.key === "ArrowUp")) {
      e.preventDefault();
      palette.move(e.key === "ArrowDown" ? 1 : -1);
    } else if (palette.isOpen() && e.key === "Enter") {
      e.preventDefault();
      palette.execute();
    }
  });
  boot();
})();
