(function () {
  "use strict";
  const sdk = window.jodooSDK;
  const runtime = window.jodooRuntime;
  if (!sdk) throw new Error("jodoo semantic SDK is not loaded");
  if (!runtime) throw new Error("jodoo runtime is not loaded");

  const params = new URLSearchParams(window.location.search);
  const initialUid = Number(params.get("uid")) || Number(localStorage.getItem("jodoo_uid")) || 1;
  const $ = (id) => document.getElementById(id);
  const escapeHtml = runtime.escapeHtml;

  /* --- Shell-level semantic services (no view rendering lives here) --- */
  const services = sdk.services;
  const bus = new sdk.EventBus();
  const client = new sdk.RPCClient({ uid: initialUid });
  const session = new sdk.SessionManager(client, bus);
  const actions = new sdk.ActionManager(client, { services: services, name: "jodoo" });
  const search = new sdk.SearchManager(bus, { uid: initialUid });
  const names = new sdk.DisplayNames(client);
  const gate = new runtime.AsyncGate();
  const onchangeManager = new sdk.OnchangeManager(client, { bus, gate });
  const wasmDomain = sdk.wasmDomain;
  services.register("gate", () => gate);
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
  const bridge = runtime.installAddonBridge(window, { bus, actions, client });

  const shellStore = new runtime.Store();
  const state = shellStore.data;
  Object.assign(state, {
    session: {}, menus: {}, apps: [], generation: 0,
    activeApp: null, tabs: [], activeTab: null, action: null, actionName: null,
    model: null, fields: {}, views: {}, ir: {}, viewType: "list",
    domain: [], filters: [], groupby: [], order: "", limit: 20, offset: 0,
    groupbyField: null, search: search, names: names
  });
  /** Per-view store: only the active view's records and UI state live here. */
  const viewStore = new runtime.ViewStore();
  for (const key of ["records", "total", "expandedGroups", "calendarMonth"])
    Object.defineProperty(state, key, {
      enumerable: true,
      get: () => viewStore.data[key],
      set: (value) => { viewStore.data[key] = value; }
    });

  const shellOutlets = runtime.installShellOutlets(services, { state });
  let menuTree = new runtime.MenuTree({});
  const viewBuilder = runtime.createViewBuilder(services, gate);
  const formBuilder = new runtime.ViewBuilder(services, gate);
  // My Profile edits whitelisted fields only; avoid res.users dataset onchange RPCs
  // that non-superusers cannot run under record-level ACLs.
  const profileEnv = {
    get: (name) => name === "onchange"
      ? { run: () => Promise.resolve(null) } : services.get(name),
    has: (name) => services.has(name),
    names: () => services.names()
  };
  const profileBuilder = new runtime.ViewBuilder(profileEnv, gate);
  const searchView = new runtime.SearchView({
    env: services, state, search, names, client, session,
    notify: (m, l) => notify(m, l), renderActiveView: () => renderActiveView()
  }, services);

  /** Composable shell chrome: child components own their own DOM regions. */
  const chrome = new runtime.ShellChrome({
    store: shellStore,
    onSelectApp: (app) => selectApp(app),
    onOpenMenu: (menu) => openMenu(menu),
    onActivateTab: (kind, index) => {
      if (kind === "close") return closeTab(index);
      state.activeTab = index;
      setAppDrawer(false);
      chrome.refresh();
      const tab = state.tabs[state.activeTab];
      if (tab) {
        $("crumb").textContent = tab.title;
        actionContainer.setAction(state.action, tab.title);
      }
      state.tabs[state.activeTab].render();
    },
    onSwitchView: (mode) => actionContainer.switchView(mode)
  }, services);
  chrome.mount({
    apps: $("apps"), nav: $("nav"), tabs: $("tabs"), viewSwitcher: $("view-switcher")
  });

  /** Odoo NavBar identity: systray registry consumption and user menu items. */
  const navbarEnv = { services: services, bus: bus };
  const navbar = new runtime.NavBar({ store: shellStore }, navbarEnv);
  const userMenuHost = $("user-menu") && $("user-menu").querySelector(".o_dropdown_menu");
  navbar.mount({ systray: $("systray"), userMenu: userMenuHost });

  let actionContainer = null;
  let dataset = null;
  /** Odoo control panel: breadcrumb, pager, cog action menu and search view slots. */
  const controlPanel = new runtime.ControlPanel({
    store: shellStore, search, env: services, state,
    searchView: searchView,
    getSelectedIds: () => actionContainer ? actionContainer.selectedIds() : [],
    onNew: () => openForm(state.model, null),
    onExport: () => {
      const current = viewBuilder.current();
      if (current && typeof current.exportCsv === "function") current.exportCsv();
      else notify("No exportable view", "warn");
    },
    onRefresh: () => renderActiveView(),
    renderActiveView: () => renderActiveView()
  }, services);
  controlPanel.mount($("search-bar"));
  const cog = controlPanel.cog;

  /** Odoo action container: owns the active action and its view lifecycle. */
  actionContainer = new runtime.ActionContainer({
    store: shellStore, viewStore, gate, viewBuilder, search, names, client, dataset,
    actions, session, sdk, chrome, searchView, controlPanel,
    resolveViewSurface: runtime.resolveViewSurface,
    viewSurfaceId: runtime.viewSurfaceId,
    viewContext: () => viewContext(),
    syncSearchState: () => syncSearchState(),
    encodeHash: () => encodeHash(),
    setBreadcrumb: (text) => { $("crumb").textContent = text; },
    openForm: (model, id) => openForm(model, id),
    enrichSearchSpec: (fields) => enrichSearchSpec(fields),
    fallback: (surface, reason) => renderFallback(surface, reason),
    notify: (m, l) => notify(m, l),
    fail: (e) => fail(e)
  }, services);
  actionContainer.mount({
    controlPanel: $("search-bar"), content: $("content"), viewSwitcher: $("view-switcher")
  });

  /** SDK contracts for addon components and browser shell. */
  const components = Object.create(null);
  window.jodooComponents = {
    register(tag, component) {
      if (!tag || !component || typeof component.mount !== "function")
        throw new Error("invalid client component: " + tag);
      if (tag.startsWith("__")) throw new Error("invalid client component tag");
      components[tag] = component;
      sdk.registry.category("actions").add(tag, component, { force: true });
      return this;
    },
    get(tag) { return components[tag] || null; }
  };

  const notifications = new runtime.NotificationCenter(50);
  function notify(message, level) {
    const entry = notifications.push(message, level);
    bus.emit("notify", entry);
    return entry;
  }
  bus.on("notify", (entry) => {
    const box = $("notifications");
    if (!box) return;
    const item = document.createElement("div");
    item.className = "toast " + entry.level;
    item.textContent = entry.message;
    box.appendChild(item);
    setTimeout(() => item.remove(), 4000);
    const badge = $("notification-count");
    if (badge) badge.textContent = String(notifications.unreadCount);
  });
  function fail(e) { notify(e && e.message ? e.message : e, "error"); }
  bus.on("onchange:warning", (w) => {
    notify(w && (w.message || w.title) ? (w.message || w.title) : "Warning", "warn");
  });
  bus.on("download", (file) => {
    if (typeof Blob === "function" && typeof URL !== "undefined" && URL.createObjectURL) {
      const url = URL.createObjectURL(new Blob([file.content], { type: file.mime }));
      const link = document.createElement("a");
      link.href = url;
      link.download = file.filename;
      document.body.appendChild(link);
      link.click();
      link.remove();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
    notify("Exported " + file.filename, "ok");
  });

  function applySessionInfo(sess) {
    const info = runtime.extractSessionState(sess);
    state.session = sess || {};
    state.sessionInfo = info;
    session.name = info.name || session.name;
    session.companyId = info.companyId;
    session.userContext = info.userContext;
    const avatar = $("user-avatar");
    if (avatar) {
      const label = session.name || ("UID " + session.uid);
      avatar.textContent = String(label).slice(0, 1).toUpperCase();
      avatar.title = label;
    }
    return info;
  }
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
  dataset = {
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
  controlPanel.props.dataset = dataset;
  actionContainer.props.dataset = dataset;
  function controller(method, path, body) { return client.controller(method, path, body); }

  /** Odoo-style fallback filters and group-bys derived from field metadata. */
  function enrichSearchSpec(fields) {
    const meta = fields || {};
    if (!search.spec.filters.length) {
      for (const [name, field] of Object.entries(meta)) {
        if (!field || field.type !== "selection" || !Array.isArray(field.selection)) continue;
        const options = field.selection.map((s) => Array.isArray(s) ? [s[0], s[1] || s[0]] : [s, s]);
        const label = field.string || name;
        for (const [code, text] of options) {
          if (!/^[a-zA-Z0-9_]+$/.test(String(code))) continue;
          search.spec.filters.push({
            name: "filter_" + name + "_" + code,
            string: label + ": " + text,
            domain: "[('" + name + "','=','" + code + "')]",
            context: "", separator: "/", defaultFilter: false
          });
        }
      }
    }
    if (!search.spec.groupbys.length) {
      for (const [name, field] of Object.entries(meta)) {
        if (!field || (field.type !== "selection" && field.type !== "many2one")) continue;
        search.spec.groupbys.push({ name: name, string: field.string || name,
          domain: "", context: "" });
      }
    }
  }

  function viewContext() {
    return {
      model: state.model, env: services, state: viewStore.data, store: viewStore, gate,
      fields: state.fields, views: state.views,
      ir: state.ir, irByType: state.ir, domain: state.domain, viewType: state.viewType,
      search, names, client, dataset, actions, session, notify, fail,
      openForm, openAction: loadAction, renderActiveView, notifications
    };
  }

  window.jodoo = {
    escapeHtml, notify, api, post, rpc, dataset, controller,
    openForm, refreshRecords: (token) => viewBuilder.current()
      ? viewBuilder.current().refreshRecords(token) : Promise.resolve(null),
    renderActiveView,
    sdk, runtime, bridge, viewBuilder, formBuilder,
    gate, shellStore, viewStore, chrome, navbar, actionContainer, controlPanel, cog,
    bus, actions, session, client, search, names, onchangeManager, registry: sdk.registry,
    services, shell, shellOutlets, theme, palette, drawer, wasmDomain,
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
  sdk.define("web.fields", [], () => runtime.widgets);
  sdk.define("web.renderers", [], () => runtime.viewRegistry);
  sdk.define("web.cogRegistry", [], () => runtime.cogRegistry);
  sdk.define("web.NavBar", [], () => runtime.NavBar);
  sdk.define("web.MenuDropdown", [], () => runtime.MenuDropdown);
  sdk.define("web.UserMenu", [], () => runtime.UserMenu);
  sdk.define("web.core", [], () => ({ bus, client, session, actions, registry: sdk.registry }));
  sdk.define("web.app", [], () => window.jodoo);

  /* --- Shell chrome composition --- */
  function closeTab(index) {
    if (index < 0 || index >= state.tabs.length) return;
    state.tabs.splice(index, 1);
    state.activeTab = state.tabs.length ? Math.min(index, state.tabs.length - 1) : null;
    chrome.refresh();
    if (state.activeTab == null) {
      actionContainer.close();
      $("crumb").textContent = "Applications";
      setAppDrawer(true);
    } else {
      const tab = state.tabs[state.activeTab];
      $("crumb").textContent = tab.title;
      actionContainer.setAction(state.action, tab.title);
      tab.render();
    }
  }
  function openTab(title, renderer) {
    const index = state.tabs.length;
    state.tabs.push({ title: title, render: renderer });
    state.activeTab = index;
    chrome.refresh();
    renderer();
    return index;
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
    if (state.activeApp && state.activeApp.menuId) p.set("menu_id", String(state.activeApp.menuId));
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

  /* --- Action and workspace orchestration --- */
  function renderFallback(surface, reason) {
    const url = runtime.buildFallbackUrl({ surface, reason });
    $("content").innerHTML = runtime.fallbackNoticeHtml(surface, reason, url);
    $("content").dataset.shellActive = "fallback";
    return runtime.handoffToFallback({ surface, reason });
  }
  actions.setUncommittedChangesCheck(() => {
    for (const built of [formBuilder.current(), viewBuilder.current()])
      if (built && built.record && built.record.isDirty) return false;
    return true;
  });
  actions.setDispatcher((act, index, ctx) => {
    if (!act) { closeTab(state.tabs.length - 1); return; }
    switch (act.type) {
      case "ir.actions.act_window":
        state.action = act.xmlid || (act.id ? String(act.id) : null);
        state.actionName = act.name || act.res_model;
        openTab(act.name || act.res_model,
          () => openView(act.res_model, act.view_mode || "list,form,search",
            typeof act.domain === "string" ? sdk.Domain.parseString(act.domain) : (act.domain || []),
            { resId: act.res_id }));
        break;
      case "ir.actions.act_url":
        notify("URL action: " + (act.url || ""), "info");
        break;
      case "ir.actions.client": {
        const comp = (ctx && ctx.component)
          || sdk.registry.category("actions").get(act.tag)
          || components[act.tag]
          || (runtime.resolveClientActionSurface(act.tag) || {}).component;
        if (comp && typeof comp.mount === "function")
          openTab(act.name || act.tag, () => comp.mount($("content"), act, window.jodoo));
        else renderFallback(runtime.actionSurfaceId(act.tag), "unimplemented-client-action");
        break;
      }
      case "ir.actions.server":
        notify("Server action returned a result", "info");
        break;
      case "ir.actions.report":
        notify("Report: " + (act.report_name || act.name || ""), "info");
        break;
      default:
        renderFallback(runtime.actionSurfaceId(act.type), "unimplemented-action-type");
    }
  });

  /** Odoo app switcher drawer overlays the action workspace until an app is chosen. */
  function setAppDrawer(open) {
    const layout = document.querySelector(".o_web_client");
    if (layout) layout.classList.toggle("o_app_drawer_open", !!open);
  }
  function selectApp(app) {
    state.activeApp = app;
    $("apps").hidden = true;
    setAppDrawer(false);
    $("crumb").textContent = app.name;
    actionContainer.setAction(null, app.name);
    chrome.refresh();
    const parsed = menuTree.apps.find((a) => String(a.id) === String(app.menuId)
      || a.name === app.name);
    const item = menuTree.firstActionableItem(parsed);
    if (item && item.action) openMenuAction(item.action, item.name);
  }
  function openMenuAction(action, label) {
    if (!action || !action.action_model || !action.action_id) return;
    if (label) {
      $("crumb").textContent = label;
      state.actionName = label;
      actionContainer.setAction(null, label);
    }
    state.action = null;
    client.request("/web/action/load", {
      action_model: action.action_model, action_id: action.action_id, uid: session.uid
    }).then((act) => actions.doAction(act)).catch(fail);
  }
  function openMenu(menu) {
    if (!menu || !menu.action_model || !menu.action_id) return;
    openMenuAction({ action_model: menu.action_model, action_id: menu.action_id }, menu.name);
  }
  function loadAction(xmlid, ids) {
    state.action = xmlid;
    actions.loadAction({ xmlid: xmlid, uid: session.uid, active_ids: ids || [] })
      .then((act) => actions.doAction(act)).catch(fail);
  }
  function openView(model, modes, domain, options) {
    setAppDrawer(false);
    $("apps").hidden = true;
    return actionContainer.openView(model, modes, domain, options);
  }
  function renderActiveView(renderSearch) {
    return actionContainer.renderActiveView(renderSearch);
  }
  function openForm(model, id) {
    const modal = $("modal");
    modal.hidden = false;
    const ctx = viewContext();
    ctx.model = model;
    ctx.resId = id;
    formBuilder.mount("form", ctx, modal);
  }
  function openMyProfile() {
    const menu = $("user-menu");
    if (menu) menu.removeAttribute("open");
    return client.request("/web/profile", { uid: session.uid }).then((data) => {
      const ir = data.ir ? sdk.ArchCompiler.compile(null, data.ir)
        : sdk.ArchCompiler.compile(data.arch, null);
      if (!ir) throw new Error("My Profile form is unavailable");
      const modal = $("modal");
      modal.hidden = false;
      const ctx = viewContext();
      ctx.model = "res.users";
      ctx.resId = data.id || session.uid;
      ctx.fields = data.fields || {};
      ctx.irByType = Object.assign({}, state.ir, { form: ir });
      ctx.dataset = Object.assign({}, dataset, {
        searchRead: () => Promise.resolve({ records: [data], total: 1 })
      });
      ctx.client = Object.assign({}, client, {
        callKw: (model, method, args, kwargs) => method === "write"
          ? client.request("/web/profile", { uid: session.uid, values: (args && args[1]) || {} }, "POST")
          : client.callKw(model, method, args, kwargs)
      });
      profileBuilder.mount("form", ctx, modal);
      return data;
    }).catch(fail);
  }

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
    if (h.menu_id && !h.model) {
      const entry = menuTree.findMenuItemById(h.menu_id);
      if (entry && entry.item.action) {
        state.activeApp = entry.app;
        openMenuAction(entry.item.action, entry.item.name);
        return true;
      }
    }
    if (!h.model) return false;
    state.action = h.action || null;
    openTab(h.action || h.model, () => openView(h.model,
      "list,form,search,kanban,graph,pivot,calendar", [], { hash: h }));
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
        const records = viewStore.get("records");
        const rec = records.find((r) => String(r.id) === el.dataset.detail);
        if (!rec) return;
        const cols = Object.keys(state.fields).filter((k) => k !== "id"
          && records.some((r) => r[k] !== undefined));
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
    bindHydratedObjectButtons(root);
  }

  function bindHydratedObjectButtons(root) {
    root.querySelectorAll("button[data-object-button]").forEach((el) => {
      el.addEventListener("click", (e) => {
        e.stopPropagation();
        const ids = el.hasAttribute("data-ids") ? JSON.parse(el.dataset.ids || "[]") : [];
        dataset.callKw(state.model, el.dataset.objectButton, [ids],
          { context: search.context }).then(() => {
          notify(el.dataset.objectButton + " executed", "ok");
          renderActiveView();
        }).catch(fail);
      });
    });
  }

  function setMenus(raw) {
    state.menus = runtime.MenuTree.normalize(raw);
    menuTree = new runtime.MenuTree(state.menus);
  }
  function hydrate(payload) {
    applySessionInfo(payload.session || { uid: payload.uid, generation: payload.generation });
    setMenus(payload.menus);
    state.apps = payload.apps || [];
    state.generation = Number(payload.generation) || 0;
    session.generation = state.generation;
    $("status").textContent = "UID " + session.uid + " / generation " + state.generation;
    if (payload.model) {
      setAppDrawer(false);
      $("apps").hidden = true;
      state.model = payload.model;
      state.viewType = runtime.isSwitchableView(payload.viewType) ? payload.viewType : "list";
      state.fields = payload.fields || {};
      viewStore.patch({ records: payload.records || [], total: Number(payload.total) || 0 });
      state.views = payload.views || {};
      state.ir = Object.create(null);
      for (const mode of Object.keys(state.views)) {
        const descriptor = state.views[mode];
        const compiled = sdk.ArchCompiler.compile(descriptor && descriptor.arch,
          descriptor && descriptor.ir);
        if (compiled) state.ir[mode] = compiled;
      }
      if (state.ir.search) search.setSearchIR(state.ir.search);
      enrichSearchSpec(state.fields);
      $("crumb").textContent = state.model;
      actionContainer.setAction(null, state.model);
    }
    return loadAssets(payload.assets || []).then(() => {
      setAppDrawer(!payload.model);
      chrome.refresh();
      registerShellCommands();
      bindHydratedDom();
      const hash = readHash();
      if (payload.model && ["text", "filters", "groupby", "groupby2", "order", "offset", "limit", "aggregate"]
          .some((key) => hash[key] !== undefined)) {
        search.restore(hash);
        syncSearchState();
        renderActiveView(false);
      } else if (!payload.model) {
        applyHash();
      }
      bus.emit("shell:ready", state);
    });
  }

  function boot() {
    const missing = runtime.missingCoreShellSurfaces();
    if (missing.length) {
      const result = renderFallback(missing.join(", "), "missing-core-shell-surfaces");
      notify("Falling back on missing shell surfaces: " + missing.join(", "), "warn");
      return result;
    }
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
      applySessionInfo(sess);
      setMenus(bootData.menus);
      state.apps = bootData.apps || [];
      state.generation = bootData.generation || sess.generation || 0;
      session.generation = state.generation;
      $("status").textContent = "UID " + session.uid + " / generation " + state.generation;
      return loadAssets(bootData.assets).then(() => {
        setAppDrawer(true);
        $("apps").hidden = false;
        chrome.refresh();
        registerShellCommands();
        bus.emit("shell:ready", state);
        applyHash();
      });
    }).catch(fail);
  }

  function showApps() {
    state.activeApp = null;
    state.action = null;
    state.actionName = null;
    $("apps").hidden = false;
    setAppDrawer(true);
    $("crumb").textContent = "Applications";
    actionContainer.setAction(null, "Applications");
    chrome.refresh();
    history.replaceState(null, "", location.pathname + location.search);
  }
  function registerShellCommands() {
    palette.register({ id: "shell:apps", title: "Browse applications", category: "Shell",
      keywords: ["home", "apps"], run: showApps });
    palette.register({ id: "shell:theme", title: "Toggle color theme", category: "Settings",
      keywords: ["dark", "light"], run: () => theme.toggle() });
    palette.register({ id: "shell:notifications", title: "Notification center", category: "Shell",
      keywords: ["messages", "history"], run: showNotifications });
    palette.register({ id: "user:profile", title: "My Profile", category: "Settings",
      keywords: ["account", "user", "preferences"], run: openMyProfile });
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
  function updateNotificationBadge() {
    const badge = $("notification-count");
    if (badge) badge.textContent = String(notifications.unreadCount);
  }
  function showNotifications() {
    const entries = notifications.entries();
    const body = '<div class="o_notification_actions">'
      + '<button type="button" data-action="mark-read">Mark all as read</button>'
      + '<button type="button" data-action="clear-notifications">Clear all</button>'
      + "</div>"
      + (entries.length
        ? entries.slice().reverse().map((n) =>
          '<div class="toast ' + escapeHtml(n.level) + '" data-notification-id="' + n.id + '">'
          + (n.read ? "" : '<span class="unread-dot" aria-label="unread"></span>')
          + escapeHtml(n.message) + (n.time ? '<time>' + escapeHtml(n.time) + "</time>" : "")
          + "</div>").join("")
        : sdk.Shell.EmptyState.html("No notifications", "Recent messages appear here."));
    drawer.open("Notification center (" + notifications.unreadCount + " unread)", body);
  }
  $("drawer").addEventListener("click", (e) => {
    const target = e.target && e.target.closest ? e.target.closest("[data-action]") : null;
    if (!target) return;
    if (target.dataset.action === "mark-read") {
      notifications.markAllAsRead();
      updateNotificationBadge();
      showNotifications();
    } else if (target.dataset.action === "clear-notifications") {
      notifications.clearAll();
      updateNotificationBadge();
      showNotifications();
    }
  });

  function bind(id, type, handler) {
    const el = $(id);
    if (el) el.addEventListener(type, handler);
  }
  bind("apps-toggle", "click", () => {
    $("sidebar").classList.toggle("open");
    showApps();
  });
  bind("command-open", "click", () => palette.open());
  bind("theme-toggle", "click", () => theme.toggle());
  bind("notification-open", "click", showNotifications);
  bind("user-menu", "click", (e) => {
    const item = e.target.closest && e.target.closest('[data-action="my-profile"]');
    if (item) openMyProfile();
  });
  bind("command-palette", "click", (e) => {
    if (e.target === $("command-palette")) return palette.close();
    const item = e.target.closest("[data-command]");
    if (item) palette.execute(item.dataset.command);
  });
  bind("command-palette", "input", (e) => {
    if (e.target.classList.contains("palette-input")) palette.search(e.target.value);
  });
  bind("drawer", "click", (e) => {
    if (e.target === $("drawer") || e.target.classList.contains("drawer-close"))
      drawer.close();
  });
  bind("uid", "change", (e) => {
    session.setUid(e.target.value).then(() => {
      search.uid = session.uid;
      names.clear();
      showApps();
      boot();
    }).catch(fail);
  });
  let searchTimer = null;
  document.addEventListener("input", (e) => {
    if (!e.target || e.target.id !== "search-input") return;
    if (searchTimer) clearTimeout(searchTimer);
    const text = e.target.value;
    searchTimer = setTimeout(() => {
      search.setText(text);
      renderActiveView(false);
    }, 300);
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
