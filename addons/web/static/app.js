import * as sdk from "./sdk/index.js";
import "./runtime/index.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  if (!sdk) throw new Error("jodoo semantic SDK is not loaded");
  if (!runtime) throw new Error("jodoo runtime is not loaded");

  const initialUid = 1;
  const $ = (id) => document.getElementById(id);
  const escapeHtml = runtime.escapeHtml;

  /* --- Composition root: semantic services, stores and runtime shell UI --- */
  const services = sdk.services;
  const bus = sdk.GlobalBusPlugin.bus;
  const env = { services: Object.create(null), config: Object.create(null), bus: bus };
  let realtimeBus = null;
  const client = new sdk.RPCClient({ uid: initialUid });
  sdk.rpc.setCache(new sdk.RPCCache({ storage: "indexedDB" }));
  const session = new sdk.SessionManager(client, bus, { storage: localStorage });
  const actions = new sdk.ActionManager(client, { services: services, name: "jodoo",
    storage: localStorage });
  const search = new sdk.SearchModel({ bus, uid: initialUid, storage: localStorage });
  const orm = new sdk.ORMManager(client, { context: () => session.context() });
  const names = new sdk.DisplayNames(client, { orm: orm, bus: bus });
  const gate = new runtime.AsyncGate();
  const onchangeManager = new sdk.OnchangeManager(client, { bus, gate, context: () => session.context() });
  const wasmDomain = sdk.wasmDomain;
  const shell = sdk.shell;
  const theme = new runtime.Theme();
  theme.init();
  const palette = new runtime.CommandPalette({ root: $("command-palette") });
  const drawer = new runtime.Drawer({ root: $("drawer") });
  const notifications = new runtime.NotificationCenter(50);
  function notificationLevel(entry) {
    const explicit = entry && entry.options && entry.options.level;
    if (explicit) return explicit;
    return ({ success: "ok", warning: "warn", danger: "error", info: "info" })[entry.type] || "info";
  }
  function syncNotificationBadge() {
    const badge = $("notification-count");
    if (badge) badge.textContent = String(notifications.unreadCount);
  }
  const notificationHost = {
    add(entry) {
      const legacy = notifications.push(entry.message, notificationLevel(entry));
      if (entry.title) legacy.title = entry.title;
      legacy.pluginEntry = entry;
      entry.legacy = legacy;
      bus.emit("notify", legacy);
      syncNotificationBadge();
    },
    remove(entry) {
      const legacy = entry && entry.legacy;
      if (!legacy) return;
      const index = notifications.items.indexOf(legacy);
      if (index >= 0) notifications.items.splice(index, 1);
      syncNotificationBadge();
    }
  };
  const pluginConfig = {
    bus: bus, document: document, root: document.body, host: notificationHost
  };
  env.config.bus = bus;
  const pluginManager = new sdk.PluginManager(env, pluginConfig);
  env.plugins = pluginManager;
  pluginManager.startPlugins([sdk.ErrorServicePlugin, sdk.EnvBusBridgePlugin, sdk.GlobalBusPlugin,
    sdk.NotificationPlugin, sdk.DialogPlugin, runtime.OverlayPlugin,
    sdk.LegacyServiceStarterPlugin]);
  const notification = pluginManager.getPluginById("notification");
  const dialog = pluginManager.getPluginById("dialog");
  onchangeManager.notify = (message, options) => notification.add(message,
    Object.assign({ type: "warning" }, options || {}));
  class FormWarningDialog extends sdk.ErrorDialogs.WarningDialog {
    constructor(env, props) {
      super({ message: props && props.message }, { title: props && props.title });
    }
  }
  onchangeManager.openWarningDialog = (payload) => dialog.add(FormWarningDialog, payload);
  const debugMode = { isActive: () => false };
  const errorDispatcher = new sdk.ErrorDispatcher({
    user: { isInternalUser: session.isInternalUser },
    debugMode: debugMode,
    testMode: session.testMode,
    notify: (descriptor, error) => {
      const d = descriptor && typeof descriptor === "object" ? descriptor : {};
      const text = d.message && d.title ? d.title + ": " + d.message
        : (d.message || d.title || (error && error.message) || "Error");
      const level = d.type === "warning" ? "warn" : (d.type === "info" ? "info" : "error");
      if (typeof notify === "function") notify(text, level);
    },
    openDialog: (entry, error) => {
      const title = (entry && entry.title) || "Error";
      const message = error && error.message ? error.message : "";
      if (typeof notify === "function") notify(title + ": " + message, "error");
    },
    reload: () => {
      if (window.location && typeof window.location.reload === "function") window.location.reload();
    }
  });
  pluginConfig.dispatcher = errorDispatcher;
  services.register("gate", () => gate);
  services.register("bus", () => bus);
  services.register("realtimeBus", () => realtimeBus);
  services.register("rpc", () => client);
  services.register("session", () => session);
  services.register("orm", () => orm);
  services.register("actions", () => actions);
  services.register("search", () => search);
  services.register("displayNames", () => names);
  services.register("onchange", () => onchangeManager);
  services.register("errorDispatcher", () => errorDispatcher);
  services.register("notification", () => notification);
  services.register("dialog", () => dialog);
  services.register("theme", () => theme);
  services.register("commandPalette", () => palette);
  services.register("drawer", () => drawer);
  services.register("wasmDomain", () => wasmDomain);
  services.start(env);
  const serviceAliases = sdk.registry.category("services");
  for (const name of services.names()) {
    const value = services.get(name);
    if (value !== null && value !== undefined) serviceAliases.add(name, value, { force: true });
  }
  serviceAliases.add("action", actions, { force: true });
  shell.register("controlPanel", "search", (ctx) => ctx.model ? "search:" + ctx.model : "");
  shell.register("workspace", "content", (ctx) => ctx.viewType || "apps");
  shell.register("statusBar", "generation", (ctx) => "generation:" + (ctx.generation || 0));

  const shellStore = new runtime.Store();
  const state = shellStore.data;
  Object.assign(state, {
    session: {}, menus: {}, apps: [], generation: 0,
    activeApp: null, activeMenuId: null, breadcrumbs: [], activeBreadcrumb: null,
    action: null, actionName: null,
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

  /** §10.4.5 view state ownership, callback recorders, lifecycle and dirty guards. */
  const viewStateSession = {
    get action() { return state.action; },
    get lang() {
      return (state.sessionInfo && state.sessionInfo.userContext
        && state.sessionInfo.userContext.lang) || session.context().lang || "";
    },
    router: null
  };
  const viewState = new sdk.ViewStateManager({
    bus, session: viewStateSession,
    storage: typeof sessionStorage !== "undefined" ? sessionStorage : null,
    prefsStorage: localStorage, location, history,
    userContext: () => session.context()
  });
  services.register("viewState", () => viewState);
  serviceAliases.add("viewState", viewState, { force: true });
  state.searchPanelProfile = { expanded: true, scrollTop: 0, sidebarExpanded: true, width: 0 };

  let menuService = null;
  const uiConfig = {
    $, document, window, history, location, escapeHtml,
    setTimeout: (fn, delay) => setTimeout(fn, delay),
    clearTimeout: (id) => clearTimeout(id),
    sdk, runtime, bus, env, notifications, notification, dialog, theme, palette, drawer,
    session, search, names, orm, client, actions, gate, services, errorDispatcher,
    viewState, state, shellStore, viewStore,
    confirmLeaveDirty: null,
    clearWorkspaceOnError: () => {
      if (!offlineBlocked)
        clearWorkspace("The selected action could not be loaded from the server.", "Action unavailable");
    },
    menuTree: () => menuTree,
    menuService: () => menuService,
    viewContext: () => viewContext(),
    onHashChange: () => applyHash(),
    onFormClose: () => {
      if (actionContainer && actionContainer.inlineForm) {
        actionContainer.closeForm();
        return;
      }
      $("modal").hidden = true;
      if (controlPanel) controlPanel.update({ mode: "read", form: false, formIndex: null });
      ui.renderActiveView();
    }
  };
  /** Root application menu id for an app descriptor. */
  function appRootId(app) {
    return app && (app.menuId != null ? app.menuId : app.id);
  }
  const ui = new runtime.ShellUi(uiConfig);
  const notify = (m, l) => ui.notify(m, l);
  const fail = (e) => ui.fail(e);

  let offlineBlocked = false;
  function clearWorkspace(message, title) {
    const content = $("content");
    if (content) {
      runtime.dom.replace(content, [runtime.dom.create("div",
        { class: "empty-state o_offline_state", role: "alert" }, [
          runtime.dom.create("strong", { text: title }),
          runtime.dom.create("p", { text: message })
        ])]);
      content.dataset.shellActive = "offline";
    }
    const bar = $("search-bar");
    if (bar) runtime.patchElement(bar, "");
  }
  /** Server disconnect is fail-closed: no cached action, view or menu stays open. */
  function enterOffline() {
    if (offlineBlocked) return;
    offlineBlocked = true;
    sdk.rpc.offline = true;
    if (actionContainer) actionContainer.close();
    clearWorkspace(
      "The server is unreachable. Cached pages cannot be opened; reconnect and reload to continue.",
      "Server disconnected");
    const nav = $("nav");
    if (nav) runtime.patchElement(nav, "");
    if ($("apps")) $("apps").hidden = true;
    if ($("modal")) $("modal").hidden = true;
    notify("Server disconnected; cached pages are unavailable", "error");
  }
  function leaveOffline() {
    if (!offlineBlocked) return;
    offlineBlocked = false;
    sdk.rpc.offline = false;
    if (window.location && typeof window.location.reload === "function")
      window.location.reload();
  }
  bus.on("session:connection", (offline) => (offline ? enterOffline() : leaveOffline()));
  if (typeof window !== "undefined" && typeof window.addEventListener === "function") {
    window.addEventListener("offline", () => enterOffline());
    window.addEventListener("online", () => {
      session.pingVersion().then((ok) => { if (ok) leaveOffline(); }).catch(() => {});
    });
  }
  /** Odoo ir.actions.report output: download or open the generated /report/... document. */
  function openReportResult(result, action, options) {
    const url = result && typeof result.url === "string" ? result.url : "";
    if (!/^\/report\/(pdf|html|text)\//.test(url)) {
      notify("Invalid report URL", "warn");
      return Promise.resolve(null);
    }
    const download = options && options.download !== undefined
      ? !!options.download : !url.startsWith("/report/html/");
    const href = new URL(url, window.location.href).href;
    if (!download && typeof window.open === "function") {
      const win = window.open(href, "_blank");
      if (win && typeof sessionStorage !== "undefined") {
        try {
          const restore = viewState.withNewWindowStorage(sessionStorage, win.sessionStorage,
            ["current_action", "current_state"]);
          if (typeof restore === "function") restore();
        } catch (e) { /* cross-origin new window */ }
      }
      notify("Report ready: " + (result.filename || (action && action.name) || "Report"), "ok");
      return Promise.resolve(result);
    }
    const link = document.createElement("a");
    link.href = href;
    link.rel = "noopener";
    if (download) link.download = result.filename || "report.pdf";
    else link.target = "_blank";
    link.style.display = "none";
    document.body.appendChild(link);
    link.click();
    link.remove();
    notify("Report ready: " + (result.filename || (action && action.name) || "Report"), "ok");
    return Promise.resolve(result);
  }
  actions.setReportHandler((result, action, options) => openReportResult(result, action, options));
  const bridge = runtime.installAddonBridge(window, { bus, actions, client });

  const shellOutlets = runtime.installShellOutlets(env, { state });
  let menuTree = new runtime.MenuTree({});
  const viewBuilder = runtime.createViewBuilder(env, gate);
  const formBuilder = new runtime.ViewBuilder(env, gate);
  uiConfig.formBuilder = formBuilder;
  const searchView = new runtime.SearchView({
    env: env, state, search, names, client, session,
    notify: (m, l) => notify(m, l), renderActiveView: () => ui.renderActiveView()
  }, env);

  /** Composable shell chrome: child components own their own DOM regions. */
  const chrome = new runtime.ShellChrome({
    store: shellStore,
    onSelectApp: (app) => {
      if (!offlineBlocked) ui.selectApp(app);
    },
    onOpenMenu: (menu) => {
      if (offlineBlocked) return;
      const proceed = () => {
        if (menu) {
          const appRef = menu.app_id || menu.menuId
            || (menu.appID !== undefined && menu.appID !== false ? menu.appID : null);
          const root = appRef != null && state.menus[String(appRef)];
          if (root) state.activeApp = root;
          state.activeMenuId = menu.id;
        }
        ui.openMenu(menu);
        chrome.refresh();
      };
      const allowed = guardNavigation();
      if (allowed && typeof allowed.then === "function")
        allowed.then((ok) => { if (ok) proceed(); });
      else if (allowed !== false) proceed();
    },
    onSwitchView: (mode) => actionContainer.switchView(mode)
  }, env);
  chrome.mount({
    apps: $("apps"), brand: $("menu-brand"), nav: $("nav")
  });
  uiConfig.chrome = chrome;

  /** Odoo NavBar identity: systray registry consumption and user menu items. */
  const navbarEnv = env;
  const navbar = new runtime.NavBar({
    store: shellStore,
    onOpenDiscuss: () => {
      ui.setAppDrawer(false);
      actions.doAction({ type: "ir.actions.client", tag: "mail.discuss", name: "Discuss" });
    }
  }, navbarEnv);
  const userMenuHost = $("user-menu") && $("user-menu").querySelector(".o_user_menu_items_host");
  navbar.mount({ systray: $("systray"), userMenu: userMenuHost });
  bus.on("company:switched", (payload) => {
    applySessionInfo(payload);
    navbar.refresh();
    if (window.location && typeof window.location.reload === "function")
      window.location.reload();
  });

  let actionContainer = null;
  let dataset = null;
  /** Odoo control panel: breadcrumb, pager, cog action menu and search view slots. */
  const controlPanel = new runtime.ControlPanel({
    store: shellStore, search, env: env, state, client, dataset,
    searchView: searchView, viewSwitcher: chrome.regions.viewSwitcher,
    getSelectedIds: () => actionContainer
      ? (actionContainer.inlineForm
        ? (actionContainer.formResId ? [actionContainer.formResId] : []) : actionContainer.selectedIds())
      : [],
    onNew: () => ui.openForm(state.model, null),
    onEdit: (id) => {
      if (actionContainer && actionContainer.inlineForm) actionContainer.editForm();
      else {
        state.forceEdit = true;
        ui.openForm(state.model, id);
        state.forceEdit = false;
      }
    },
    onBreadcrumb: (index) => {
      if (actionContainer && actionContainer.inlineForm) {
        const leave = confirmLeaveDirty();
        if (leave && typeof leave.then === "function")
          leave.then((allowed) => { if (allowed) uiConfig.onFormClose(); });
        else if (leave !== false) uiConfig.onFormClose();
        return;
      }
      activateBreadcrumb(index);
    },
    onFormNavigate: (index) => actionContainer && actionContainer.navigateForm(index),
    onSave: () => {
      const form = actionContainer && actionContainer.inlineForm
        ? formBuilder.current() : viewBuilder.current();
      if (form && typeof form.save === "function") form.save();
      else notify("No active form to save", "warn");
    },
    onDiscard: () => {
      const form = actionContainer && actionContainer.inlineForm
        ? formBuilder.current() : viewBuilder.current();
      if (form && typeof form.close === "function") form.close();
      else uiConfig.onFormClose();
    },
    onDelete: (ctx) => confirmDelete(ctx.ids.length).then((ok) => ok
      ? controlPanel.cog.call("unlink", ctx.ids, undefined,
        "Deleted " + ctx.ids.length + " record(s)")
      : null),
    onExport: (ctx) => {
      const current = viewBuilder.current();
      if (current && typeof current.exportCsv === "function")
        current.exportCsv(ctx && ctx.ids);
      else notify("No exportable view", "warn");
    },
    onPrint: (ctx, report) => {
      const reports = cog && Array.isArray(cog.boundReports) ? cog.boundReports : [];
      const chosen = report || reports.find((r) => r && (!r.model || r.model === ctx.model)
        && r.report_type === "qweb-pdf")
        || reports.find((r) => r && (!r.model || r.model === ctx.model));
      if (!chosen || (chosen.id == null && !chosen.report_name)) {
        notify("No report configured for " + (ctx.model || "this model"), "warn");
        return Promise.resolve(null);
      }
      const context = ctx.search && typeof ctx.search.context === "object"
        ? ctx.search.context : {};
      return post("/web/action/report", {
        action_id: chosen.id != null ? chosen.id : null,
        report_name: chosen.id != null ? null : chosen.report_name,
        format: chosen.report_type === "qweb-html" ? "html"
          : chosen.report_type === "qweb-text" ? "text" : "pdf",
        active_ids: ctx.ids || [],
        active_id: ctx.activeId,
        context: context,
        uid: session.uid
      }).then((data) => {
        const result = data && data.url ? data : (data && data.result);
        if (!result || !result.url) throw new Error("report generation returned no URL");
        return openReportResult(result, chosen, { download: true });
      }).catch(fail);
    },
    onBoundAction: (action, ctx) => post("/web/action/run", Object.assign({}, {
      action_id: action.id, active_model: ctx.model,
      active_ids: ctx.ids, active_id: ctx.activeId,
      uid: session.uid
    }, ctx.search && typeof ctx.search.context === "object" ? ctx.search.context : {}))
      .then(() => {
        notify((action.name || "Action") + " executed for " + ctx.ids.length + " record(s)", "ok");
        ui.renderActiveView();
      }).catch(fail),
    notify: (m, l) => notify(m, l),
    onRefresh: () => ui.renderActiveView(),
    renderActiveView: () => ui.renderActiveView()
  }, env);
  const cog = controlPanel.cog;
  uiConfig.controlPanel = controlPanel;

  /** Odoo action container: owns the active action and its view lifecycle. */
  actionContainer = new runtime.ActionContainer({
    store: shellStore, viewStore, gate, viewBuilder, search, names, client, dataset,
    actions, session, sdk, chrome, searchView, controlPanel, viewState,
    formBuilder, viewContext: () => viewContext(),
    resolveViewSurface: runtime.resolveViewSurface,
    viewSurfaceId: runtime.viewSurfaceId,
    viewContext: () => viewContext(),
    syncSearchState: () => syncSearchState(),
    encodeHash: () => encodeHash(),
    restoreSharedSearch: (hash) => restoreSharedSearch(hash),
    openForm: (model, id) => ui.openForm(model, id),
    enrichSearchSpec: (fields) => runtime.enrichSearchSpec(search, fields),
    fallback: (surface, reason) => renderFallback(surface, reason),
    notify: (m, l) => notify(m, l),
    fail: (e) => fail(e)
  }, env);
  actionContainer.mount($("action-container"));
  uiConfig.actionContainer = actionContainer;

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

  function startRealtimeBus(info) {
    const port = Number(info && info.busPort) || 0;
    if (!port || realtimeBus) return;
    realtimeBus = new sdk.RealtimeBus({
      uid: session.uid,
      busPort: port,
      channels: [["res.users", session.uid], "database"],
      eventBus: bus,
      wsFactory: window.WebSocket ? (url) => new WebSocket(url) : null,
      onNotification: (payload) => {
        if (payload && (payload.kind === "record_update" || payload.kind === "reload")) {
          if (ui) ui.renderActiveView();
        }
      }
    });
    realtimeBus.connect();
  }

  /** Accepts only CSP-safe data image URLs and same-origin asset paths. */
  function safeAvatarSrc(value) {
    if (typeof value !== "string") return null;
    const src = value.trim();
    if (/^data:image\/(?:png|jpeg|gif|webp);base64,[A-Za-z0-9+/=]+$/.test(src)
        && src.length <= 360000) return src;
    if (/^\/web\/(?:content|image)\/[A-Za-z0-9_?=&./-]+$/.test(src)) return src;
    return null;
  }

  function applySessionInfo(sess) {
    if (sess && typeof sess === "object" && (sess.uid !== undefined || sess.user_context !== undefined
        || sess.is_system !== undefined || sess.user !== undefined))
      session.applyInfo(sess);
    const info = runtime.extractSessionState(sess);
    state.session = sess || {};
    state.sessionInfo = info;
    session.name = info.name || session.name;
    session.companyId = info.companyId;
    session.userContext = info.userContext;
    if (sdk.rpc.cache && typeof sdk.rpc.cache.setNamespace === "function")
      sdk.rpc.cache.setNamespace(String(session.generation || (sess && sess.generation) || 0)
        + ":" + String(session.registryHash || (sess && sess.registry_hash) || ""));
    if (sess && typeof sess.lang === "string" && sess.lang) client.context.lang = sess.lang;
    viewState.loadState(sess);
    viewState.onMounted();
    if (window.odoo) window.odoo.info = session.odooInfo;
    const label = session.name || ("UID " + session.uid);
    const avatar = $("user-avatar");
    if (avatar) {
      const initial = $("user-avatar-initial");
      if (initial) initial.textContent = String(label).slice(0, 1).toUpperCase();
      else avatar.textContent = String(label).slice(0, 1).toUpperCase();
      avatar.title = label;
    }
    const userName = $("user-name");
    if (userName) userName.textContent = label;
    const avatarSrc = safeAvatarSrc(sess && sess.avatar);
    for (const id of ["user-avatar-image", "user-menu-avatar"]) {
      const img = $(id);
      if (!img) continue;
      if (avatarSrc) {
        img.src = avatarSrc;
        img.hidden = false;
      } else {
        img.removeAttribute("src");
        img.hidden = true;
      }
    }
    if (avatar) avatar.classList.toggle("o_user_avatar_has_image", !!avatarSrc);
    if ($("user-avatar-initial")) $("user-avatar-initial").hidden = !!avatarSrc;
    if (document.body && document.body.classList)
      document.body.classList.toggle("o_is_superuser", !!(session.isSystem || session.isAdmin));
    if (navbar && navbar.mounted) navbar.refresh();
    startRealtimeBus(sess);
    return info;
  }
  function noteGeneration(gen) {
    if (!gen) return;
    if (session.generation && Number(gen) !== Number(session.generation)) {
      session.generation = Number(gen);
      shellStore.set("generation", session.generation);
      $("status").textContent = "Active";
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
      client.callKw(model, method, args || [], kwargs || {}),
    callButton: (model, method, args, kwargs) =>
      client.callButton(model, method, args || [], kwargs || {}),
    loadViews: (model, views, options) => {
      // JWC-VIEW-004: derive Odoo 20 get_views options from live shell/debug state.
      const opt = Object.assign({
        toolbar: true,
        load_filters: true,
        mobile: !!shellStore.get("isSmall"),
        debug: debugMode.isActive()
      }, options || {});
      if (opt.action_id === undefined && /^\d+$/.test(String(state.action || "")))
        opt.action_id = Number(state.action);
      if (opt.embedded_action_id === undefined && state.embeddedActionId != null)
        opt.embedded_action_id = state.embeddedActionId;
      if (opt.embedded_parent_res_id === undefined && state.embeddedParentResId != null)
        opt.embedded_parent_res_id = state.embeddedParentResId;
      return client.loadViews(model, views, opt).then(watchGeneration);
    },
    readGroup: (model, groupby, domain, aggregates) =>
      client.request("/web/dataset/read_group", {
        model: model, groupby: sdk.RPCClient.list(groupby), domain: domain || [],
        aggregates: sdk.RPCClient.list(aggregates || []), uid: session.uid
      }).then(watchGeneration)
  };
  controlPanel.updateProps({ dataset: dataset });
  actionContainer.updateProps({ dataset: dataset });
  uiConfig.dataset = dataset;
  function controller(method, path, body) { return client.controller(method, path, body); }

  function viewContext() {
    return {
      model: state.model, env: env, state: viewStore.data, store: viewStore, gate,
      fields: state.fields, views: state.views,
      ir: state.ir, irByType: state.ir, domain: state.domain, viewType: state.viewType,
      activeActions: sdk.ArchCompiler.activeActions(state.ir && state.ir[state.viewType]),
      searchMenuTypes: state.searchMenuTypes || null,
      search, names, client, dataset, actions, session, notify, fail,
      viewState, globalState: viewState.globalState,
      searchPanelProfile: state.searchPanelProfile,
      forceEdit: state.forceEdit,
      openForm: (model, id) => ui.openForm(model, id),
      onFormCreated: (id) => {
        if (actionContainer && actionContainer.inlineForm) {
          actionContainer.closeForm();
          return;
        }
        ui.openForm(state.model, id);
      },
      onFormClose: () => uiConfig.onFormClose(),
      openAction: loadAction,
      renderActiveView: () => actionContainer.inlineForm
        ? actionContainer.refreshInlineForm() : ui.renderActiveView(), notifications
    };
  }

  window.jodoo = {
    escapeHtml, notify, api, post, rpc, dataset, controller,
    openForm: (model, id) => ui.openForm(model, id),
    refreshRecords: (token) => viewBuilder.current()
      ? viewBuilder.current().refreshRecords(token) : Promise.resolve(null),
    renderActiveView: () => ui.renderActiveView(),
    ui, sdk, runtime, bridge, viewBuilder, formBuilder,
    gate, shellStore, viewStore, chrome, navbar, actionContainer, controlPanel, cog,
    bus, actions, session, client, search, names, orm, onchangeManager,
    errorDispatcher, registry: sdk.registry, viewState,
    services, env, plugins: pluginManager, notification, dialog, notifications,
    shell, shellOutlets, theme, palette, drawer, wasmDomain,
    useService: runtime.useService, usePlugin: runtime.usePlugin, useBus: runtime.useBus,
    define: sdk.define, require: sdk.require, patch: sdk.patch, unpatch: sdk.unpatch,
    get state() { return state; },
    get info() { return session.odooInfo; },
    get loadMenusPromise() { return menuService && menuService.loadMenusPromise; }
  };
  if (window.odoo && typeof window.odoo === "object")
    Object.defineProperty(window.odoo, "loadMenusPromise", {
      configurable: true,
      get() { return menuService && menuService.loadMenusPromise; }
    });

  /* --- Odoo-style core modules exposed to addon scripts via define/require --- */
  sdk.define("web.shell", [], () => ({ services, env, notification, dialog, shell, theme, palette, drawer }));
  sdk.define("web.wasm", [], () => wasmDomain);
  sdk.define("web.bus", [], () => bus);
  sdk.define("web.rpc", [], () => client);
  sdk.define("web.session", [], () => session);
  sdk.define("web.orm", [], () => orm);
  sdk.define("web.onchange", [], () => onchangeManager);
  sdk.define("web.error", [], () => errorDispatcher);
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

  /* --- Routing and Odoo-style clickable action breadcrumbs --- */
  function captureActionState() {
    return {
      action: state.action, actionName: state.actionName,
      searchMenuTypes: state.searchMenuTypes,
      embeddedActionId: state.embeddedActionId,
      embeddedParentResId: state.embeddedParentResId,
      activeApp: state.activeApp, activeMenuId: state.activeMenuId
    };
  }
  function renderActiveBreadcrumb() {
    const entry = state.breadcrumbs[state.activeBreadcrumb];
    if (!entry) return;
    Object.assign(state, entry.actionState);
    actionContainer.setAction(state.action, entry.title);
    chrome.refresh();
    if (controlPanel) controlPanel.render();
    entry.render();
  }
  function activateBreadcrumb(index) {
    if (index < 0 || index >= state.breadcrumbs.length) return;
    state.breadcrumbs = state.breadcrumbs.slice(0, index + 1);
    state.activeBreadcrumb = index;
    ui.setAppDrawer(false);
    renderActiveBreadcrumb();
  }
  function closeAction() {
    document.body.classList.remove("o_client_fullscreen");
    if (state.breadcrumbs.length > 1) {
      state.breadcrumbs.pop();
      state.activeBreadcrumb = state.breadcrumbs.length - 1;
      renderActiveBreadcrumb();
      return;
    }
    state.breadcrumbs = [];
    state.activeBreadcrumb = null;
    actionContainer.close();
    state.activeApp = null;
    ui.setFormMode("read");
    ui.showApps();
  }
  function openAction(title, renderer, icon) {
    const entry = {
      title: title, render: renderer, icon: icon || "",
      actionState: captureActionState()
    };
    const last = state.breadcrumbs[state.breadcrumbs.length - 1];
    if (last && last.actionState && last.actionState.action === entry.actionState.action
        && last.title === title) {
      state.activeBreadcrumb = state.breadcrumbs.length - 1;
    } else {
      state.breadcrumbs.push(entry);
      state.activeBreadcrumb = state.breadcrumbs.length - 1;
    }
    ui.setAppDrawer(false);
    chrome.refresh();
    if (controlPanel) controlPanel.render();
    renderer();
    return state.activeBreadcrumb;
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
    const menuId = state.activeMenuId != null && state.activeMenuId !== ""
      ? state.activeMenuId : appRootId(state.activeApp);
    if (menuId != null) p.set("menu_id", String(menuId));
    if (state.viewType) p.set("view", state.viewType);
    const s = search.serialize();
    if (search.extraDomain && search.extraDomain.length)
      p.set("domain", JSON.stringify(search.extraDomain));
    if (s.text) p.set("text", s.text);
    if (s.filters.length) p.set("filters", s.filters.join(","));
    if (s.groupby) p.set("groupby", s.groupby);
    if (s.groupby2) p.set("groupby2", s.groupby2);
    if (s.order) p.set("order", s.order);
    if (s.limit !== 20) p.set("limit", String(s.limit));
    if (s.offset) p.set("offset", String(s.offset));
    if (s.aggregate !== "__count") p.set("aggregate", s.aggregate);
    history.replaceState(null, "", "#" + p.toString());
    viewState.pushState(p.toString(), { updateUrl: false });
    viewState.onMounted();
  }
  function readHash() {
    return Object.fromEntries(new URLSearchParams((location.hash || "").replace(/^#/, "")));
  }

  /** §10.4 search_url_sharing: apply URL-encoded domain/groupBy/order with fallback and diagnostics. */
  function restoreSharedSearch(hash) {
    const h = hash || {};
    const shared = {};
    for (const key of ["items", "filters", "text", "freeText", "groupby", "groupby2",
      "order", "offset", "limit", "aggregate", "searchPanel"])
      if (h[key] !== undefined) shared[key] = h[key];
    if (typeof shared.filters === "string")
      shared.filters = shared.filters.split(",").filter(Boolean);
    if (h.domain !== undefined) {
      try {
        const parsed = JSON.parse(h.domain);
        if (!Array.isArray(parsed)) throw new Error("shared domain must be an array");
        shared.domain = sdk.Domain.toRPC(sdk.Domain.parse(parsed));
      } catch (e) {
        notify("Malformed shared search domain", "warn");
      }
    }
    search.restore(shared);
    const skipped = search.lastRestoreSkipped.slice();
    let groupBys = (search.spec && search.spec.groupbys) || [];
    if (shared.groupby && !groupBys.some((g) => g.name === shared.groupby)
        && search.addCustomGroupBy(shared.groupby)) {
      groupBys = (search.spec && search.spec.groupbys) || [];
      for (const key of ["groupby", "groupby2"])
        if (skipped.includes(String(shared[key]))) skipped.splice(skipped.indexOf(String(shared[key])), 1);
    }
    for (const key of ["groupby", "groupby2"]) {
      const value = shared[key];
      if (value && !groupBys.some((g) => g.name === value)
          && !skipped.includes(String(value)))
        skipped.push(String(value));
    }
    if (skipped.length)
      notify("Some shared search filters were ignored", "warn");
    syncSearchState();
    return search;
  }

  function renderFallback(surface, reason) {
    const url = runtime.buildFallbackUrl({ surface, reason });
    runtime.dom.replace($("content"),
      runtime.fallbackNoticeElement(surface, reason, url));
    $("content").dataset.shellActive = "fallback";
    return runtime.handoffToFallback({ surface, reason });
  }
  function mountClientAction(action, component, context) {
    const payload = Object.assign({}, action, {
      context: sdk.parseClientDict(action.context),
      params: sdk.parseClientDict(action.params || (context && context.params))
    });
    const title = payload.name || payload.tag;
    state.action = payload.xmlid || (payload.id ? String(payload.id) : payload.tag);
    state.actionName = title;
    const target = payload.target || "current";
    const presentation = sdk.prepareTarget(payload, {});
    document.body.classList.remove("o_client_fullscreen");
    const mountContent = () => {
      const content = $("content");
      if (content) runtime.dom.clear(content);
      return component.mount(content, payload, window.jodoo);
    };
    if (target === "new") {
      const modal = $("modal");
      if (!modal) return openAction(title, mountContent, payload.icon);
      const header = runtime.dom.create("div", { class: "o_dialog_header" }, [
        runtime.dom.create("h3", { text: presentation.header || title }),
        runtime.dom.create("button", { type: "button", class: "o_dialog_close",
          "aria-label": "Close", text: "\u00D7" })
      ]);
      const body = runtime.dom.create("div", { class: "o_dialog_body" });
      runtime.dom.replace(modal, [runtime.dom.create("div",
        { class: "panel o_dialog_size_" + presentation.dialogSize }, [header, body])]);
      const close = () => {
        modal.hidden = true;
        runtime.dom.clear(modal);
        if (state.activeBreadcrumb != null) renderActiveBreadcrumb();
      };
      modal.querySelector(".o_dialog_close").addEventListener("click", close);
      modal.hidden = false;
      component.mount(modal.querySelector(".o_dialog_body"), payload, window.jodoo);
      return null;
    }
    if (target === "fullscreen") document.body.classList.add("o_client_fullscreen");
    if (target === "main") {
      state.breadcrumbs = [];
      state.activeBreadcrumb = null;
    }
    return openAction(title, mountContent, payload.icon);
  }

  /** Destructive cog Delete requires explicit confirmation before unlinking. */
  function confirmDelete(count) {
    const modal = $("modal");
    if (!modal) return Promise.resolve(false);
    return new Promise((resolve) => {
      let settled = false;
      const finish = (allowed) => {
        if (settled) return;
        settled = true;
        modal.hidden = true;
        runtime.dom.clear(modal);
        resolve(allowed);
      };
      const header = runtime.dom.create("div", { class: "o_dialog_header" }, [
        runtime.dom.create("h3", { text: "Delete records" }),
        runtime.dom.create("button", { type: "button", class: "o_dialog_close",
          "aria-label": "Close", text: "\u00D7" })
      ]);
      const body = runtime.dom.create("div", { class: "o_dialog_body" }, [
        runtime.dom.create("p", { class: "o_delete_confirm_message",
          text: "Delete " + count + " record" + (count === 1 ? "" : "s") + "? This cannot be undone." })
      ]);
      const footer = runtime.dom.create("div", { class: "actions o_delete_confirm_actions" }, [
        runtime.dom.create("button", { type: "button", "data-delete": "cancel", text: "Cancel" }),
        runtime.dom.create("button", { type: "button", class: "primary",
          "data-delete": "confirm", text: "Delete" })
      ]);
      runtime.dom.replace(modal, [runtime.dom.create("div",
        { class: "panel o_delete_confirm" }, [header, body, footer])]);
      modal.querySelector('[data-delete="cancel"]').addEventListener("click", () => finish(false));
      modal.querySelector('[data-delete="confirm"]').addEventListener("click", () => finish(true));
      modal.querySelector(".o_dialog_close").addEventListener("click", () => finish(false));
      modal.hidden = false;
    });
  }

  /** Unified dirty-leave prompt shared by action manager, breadcrumbs and Home. */
  function confirmLeaveDirty() {
    const root = activeFormRoot();
    const dirty = Boolean(root && (root.isDirty || (root.record && root.record.isDirty)));
    if (!dirty) return true;
    const modal = $("modal");
    if (!modal) return false;
    return new Promise((resolve) => {
      let settled = false;
      const finish = (allowed) => {
        if (settled) return;
        settled = true;
        modal.hidden = true;
        runtime.dom.clear(modal);
        resolve(allowed);
      };
      const header = runtime.dom.create("div", { class: "o_dialog_header" }, [
        runtime.dom.create("h3", { text: "Unsaved changes" }),
        runtime.dom.create("button", { type: "button", class: "o_dialog_close",
          "aria-label": "Close", text: "\u00D7" })
      ]);
      const body = runtime.dom.create("div", { class: "o_dialog_body" }, [
        runtime.dom.create("p", { class: "o_leave_confirm_message",
          text: "This record has been modified. Your changes will be discarded if you leave." })
      ]);
      const footer = runtime.dom.create("div", { class: "actions o_leave_confirm_actions" }, [
        runtime.dom.create("button", { type: "button", "data-leave": "cancel", text: "Stay" }),
        runtime.dom.create("button", { type: "button", "data-leave": "discard", text: "Discard changes" }),
        runtime.dom.create("button", { type: "button", class: "primary",
          "data-leave": "save", text: "Save and leave" })
      ]);
      runtime.dom.replace(modal, [runtime.dom.create("div",
        { class: "panel o_leave_confirm" }, [header, body, footer])]);
      modal.querySelector('[data-leave="cancel"]').addEventListener("click", () => finish(false));
      modal.querySelector('[data-leave="discard"]').addEventListener("click", () => {
        if (root && root.record && typeof root.record.discard === "function")
          root.record.discard();
        finish(true);
      });
      modal.querySelector('[data-leave="save"]').addEventListener("click", () => {
        const saved = typeof root.save === "function" ? root.save({ reload: false }) : false;
        Promise.resolve(saved).then((result) => finish(result !== false), () => finish(false));
      });
      modal.querySelector(".o_dialog_close").addEventListener("click", () => finish(false));
      modal.hidden = false;
    });
  }
  uiConfig.confirmLeaveDirty = confirmLeaveDirty;
  /** Unified guard for navigation entry points that mutate shell/menu state. */
  function guardNavigation() {
    if (typeof actions.beforeLeave === "function")
      return actions.beforeLeave(null, { root: activeFormRoot() });
    return confirmLeaveDirty();
  }
  uiConfig.guardNavigation = guardNavigation;
  actions.setUncommittedChangesCheck((action, options) => {
    if (options && options.forceLeave) return true;
    return viewState.beforeLeave(action,
      Object.assign({ root: activeFormRoot() }, options || {}))
      .then((allowed) => allowed === false ? confirmLeaveDirty() : allowed);
  });
  bus.on("action:blocked", (payload) => {
    if (payload && payload.reason === "uncommitted_changes" && $("modal").hidden)
      notify("Unsaved changes prevented leaving the record", "warn");
  });
  function activeFormRoot() {
    return formBuilder.current() || viewBuilder.current() || null;
  }
  function hasEditedX2Many(root) {
    const data = root && root.record && root.record.data;
    if (!data) return false;
    for (const value of Object.values(data)) {
      const rows = value && typeof value === "object" ? value.records : null;
      if (Array.isArray(rows) && rows.some((r) => r && r.isDirty)) return true;
    }
    return false;
  }
  if (typeof document.addEventListener === "function") {
    document.addEventListener("visibilitychange", () => {
      const modal = $("modal");
      viewState.beforeVisibilityChange(document.hidden, {
        root: activeFormRoot(),
        hasDialog: Boolean(modal && !modal.hidden),
        hasEditedX2Many: hasEditedX2Many(activeFormRoot())
      });
    });
    document.addEventListener("beforeunload", (event) => {
      const prompt = viewState.beforeUnload({ root: activeFormRoot() });
      const cancel = (text) => {
        if (!text || !event) return;
        if (typeof event.preventDefault === "function") event.preventDefault();
        event.returnValue = text;
      };
      if (prompt && typeof prompt.then === "function") prompt.then(cancel).catch(() => {});
      else cancel(prompt);
    });
  }
  actions.setDispatcher((act, index, ctx) => {
    if (!act) { closeAction(); return; }
    switch (act.type) {
      case "ir.actions.act_window": {
        const presentation = (ctx && ctx.presentation) || sdk.prepareTarget(act, {});
        state.action = act.xmlid || (act.id ? String(act.id) : null);
        search.setActionId(state.action);
        state.actionName = act.name || act.res_model;
        state.searchMenuTypes = act.search_menu_types || null;
        const embedded = ctx && (ctx.embeddedActionId !== undefined
          ? ctx.embeddedActionId : ctx.embedded_action_id);
        const selectedEmbedded = sdk.selectEmbeddedAction(act, {
          settings: (session.user && session.user.settings) || {}
        });
        state.embeddedActionId = embedded !== undefined ? embedded : selectedEmbedded;
        const parentResId = ctx && (ctx.embeddedParentResId !== undefined
          ? ctx.embeddedParentResId : ctx.embedded_parent_res_id);
        state.embeddedParentResId = parentResId != null ? parentResId : null;
        const mobileViewMode = runtime.mobileViewMode
          ? runtime.mobileViewMode(act, shellStore.get("viewportSize") || 1280) : null;
        const modeOptions = { resId: act.res_id, mobileViewMode: mobileViewMode,
          embeddedActionId: state.embeddedActionId,
          embeddedParentResId: state.embeddedParentResId,
          dialog: presentation.display.mode === "inDialog",
          readonly: presentation.readonly,
          noBreadcrumbs: presentation.noBreadcrumbs };
        const render = () => ui.openView(act.res_model, act.view_mode || "list,form,search",
          typeof act.domain === "string" ? sdk.Domain.parseString(act.domain) : (act.domain || []),
          modeOptions);
        if (presentation.display.mode === "inDialog") {
          render();
          break;
        }
        if (presentation.clearBreadcrumbs) {
          state.breadcrumbs = [];
          state.activeBreadcrumb = null;
        }
        openAction(act.name || act.res_model, render, act.icon);
        break;
      }
      case "ir.actions.act_url":
        notify("URL action: " + (act.url || ""), "info");
        break;
      case "ir.actions.client": {
        const comp = (ctx && ctx.component)
          || sdk.registry.category("actions").get(act.tag)
          || components[act.tag]
          || (runtime.resolveClientActionSurface(act.tag) || {}).component;
        if (comp && typeof comp.mount === "function")
          mountClientAction(act, comp, ctx);
        else renderFallback(runtime.actionSurfaceId(act.tag), "unimplemented-client-action");
        break;
      }
      case "ir.actions.server":
        notify("Server action returned a result", "info");
        break;
      case "ir.actions.report":
        if (ctx && ctx.report && ctx.report.url) break;
        notify("Report: " + (act.report_name || act.name || ""), "info");
        break;
      default:
        renderFallback(runtime.actionSurfaceId(act.type), "unimplemented-action-type");
    }
  });

  actions.bus.on("action:opened", () => {
    const controllers = actions.stack.map((act) => ({
      action: act.xmlid || act.id || act.tag || act.path,
      model: act.res_model,
      resId: act.res_id
    })).filter((c) => c.action || c.model);
    if (!controllers.length) return;
    actions.loadBreadcrumbs(controllers).then((merged) => {
      for (const controller of merged) {
        const target = actions.stack.find((act) =>
          String(act.xmlid || act.id || act.tag || act.path) === String(controller.action));
        if (target && controller.display_name) target.display_name = controller.display_name;
      }
      if (actions.currentAction && actions.currentAction.display_name)
        state.actionName = actions.currentAction.display_name;
    }).catch(() => {});
  });

  function showApps() {
    ui.showApps();
    if (session && typeof session.pollVersion === "function") {
      session.pollVersion().then((restarted) => {
        if (restarted && window.location && typeof window.location.reload === "function")
          window.location.reload();
      }).catch(() => {});
    }
  }
  function loadAction(xmlid, ids) {
    if (offlineBlocked) return Promise.resolve(null);
    state.action = xmlid;
    actions.loadAction({ xmlid: xmlid, uid: session.uid, active_ids: ids || [] },
      { context: session.context() })
      .then((act) => actions.doAction(act))
      .catch((err) => actions.recoverAction(err).catch(fail));
  }

  /**
   * Loads the compiled CSS bundle, registers QWeb/OWL templates from the qweb
   * controller and then loads addon CSS/JS descriptors in install order.
   * Templates must be ready before any component script or island is mounted.
   */
  function loadAssets(assets, extra) {
    const info = extra || {};
    const qweb = runtime.safeQwebPath(info.qweb);
    const compiledCss = runtime.safeCompiledPath(info.compiled && info.compiled.css);
    if (compiledCss) {
      const link = document.createElement("link");
      link.rel = "stylesheet";
      link.setAttribute("href", compiledCss);
      document.head.appendChild(link);
    }
    const list = (assets || []).filter((a) => runtime.safeAssetPath(a));
    for (const a of list) {
      if (a.kind !== "css") continue;
      const link = document.createElement("link");
      link.rel = "stylesheet";
      link.setAttribute("href", runtime.safeAssetPath(a));
      document.head.appendChild(link);
    }
    let templates = qweb ? fetch(qweb).then((res) => {
      if (!res.ok) throw new Error("cannot load qweb templates: " + qweb);
      return res.text();
    }).then((xml) => runtime.registerTemplates(xml)) : Promise.resolve();
    // Legacy per-file template descriptors remain supported for older clients.
    templates = list.filter((a) => a.kind === "xml").reduce((chain, a) =>
      chain.then(() => {
        const path = runtime.safeAssetPath(a);
        return fetch(path).then((res) => {
          if (!res.ok) throw new Error("cannot load addon template: " + path);
          return res.text();
        }).then((xml) => runtime.registerTemplates(xml));
      }), templates);
    return templates.then(() => list.filter((a) => a.kind === "js").reduce((chain, a) =>
      chain.then(() => new Promise((resolve, reject) => {
        const path = runtime.safeAssetPath(a);
        const script = document.createElement("script");
        script.src = path;
        script.onload = resolve;
        script.onerror = () => reject(new Error("cannot load addon asset: " + path));
        document.body.appendChild(script);
      })), Promise.resolve()));
  }

  /** JWC-VIEW-002: deferred js_class bundle resolution with dark/light scheme selection. */
  env.isDarkTheme = () => typeof document.cookie === "string"
    && /(?:^|;\s*)color_scheme=dark(?:;|$)/.test(document.cookie);
  env.setDialogSize = (size) => { env.config.dialogSize = size; };
  env.loadLazyBundle = (bundle, jsClass) => {
    if (!env._lazyBundles) env._lazyBundles = new Set();
    if (env._lazyBundles.has(bundle)) return Promise.resolve(false);
    env._lazyBundles.add(bundle);
    return fetch("/web/assets/" + encodeURIComponent(bundle) + "/manifest.json")
      .then((res) => res.ok ? res.json() : null)
      .then((descriptor) => {
        if (!descriptor) return false;
        const js = runtime.safeCompiledPath(descriptor.compiled && descriptor.compiled.js);
        return loadAssets([], descriptor).then(() => {
          if (!js) return false;
          return new Promise((resolve) => {
            const script = document.createElement("script");
            script.src = js;
            script.onload = () => resolve(true);
            script.onerror = () => resolve(false);
            document.body.appendChild(script);
          });
        });
      }).catch(() => false);
  };

  /** Islands handoff: only declared placeholder containers are taken over. */
  const islands = [];
  function mountIslands(payload) {
    const nodes = document.querySelectorAll
      ? document.querySelectorAll("[data-island][data-template]") : [];
    for (const node of nodes) {
      const name = node.getAttribute("data-template");
      if (!name || !runtime.templates || !runtime.templates[name]) continue;
      // The framework has no hydration: mounting clears the placeholder and
      // renders a fresh DOM subtree from the registered QWeb template.
      node.innerHTML = "";
      const islandState = () => ({ title: (payload && payload.model) || "",
        uid: session.uid, generation: shellStore.get("generation") || 0 });
      const island = runtime.mountIsland(node, name, islandState);
      if (island) islands.push(island);
    }
    return islands;
  }

  /** Guards manual hash navigation so Stay keeps the URL and shell state aligned. */
  function applyHash() {
    const allowed = guardNavigation();
    const run = () => applyHashNow();
    if (allowed && typeof allowed.then === "function")
      return allowed.then((ok) => {
        if (ok) return run();
        encodeHash();
        return false;
      });
    if (allowed === false) {
      encodeHash();
      return false;
    }
    return run();
  }

  function applyHashNow() {
    if (offlineBlocked) return false;
    const h = readHash();
    if (h.menu_id && !h.model) {
      const entry = menuTree.findMenuItemById(h.menu_id);
      if (entry && entry.item.action) {
        ui.selectApp(entry.app, entry.item);
        return true;
      }
      if (entry) {
        state.activeApp = entry.app;
        state.activeMenuId = String(h.menu_id);
        state.breadcrumbs = [];
        state.activeBreadcrumb = null;
        ui.setAppDrawer(false);
        if (actionContainer) actionContainer.setAction(null, entry.item.name || "Home");
        chrome.refresh();
        notify("Menu \"" + (entry.item.name || h.menu_id)
          + "\" has no direct action; select a submenu", "info");
        return true;
      }
      const rawMenu = state.menus && state.menus[String(h.menu_id)];
      if (rawMenu) {
        state.activeMenuId = String(h.menu_id);
        notify("Menu \"" + (rawMenu.name || h.menu_id)
          + "\" has no direct action; select a submenu", "info");
        return true;
      }
      notify("Unknown menu id: " + h.menu_id, "warn");
    }
    if (!h.model) return false;
    if (h.menu_id) {
      const entry = menuTree.findMenuItemById(h.menu_id);
      if (entry && entry.app) {
        if (state.activeApp
            && String(appRootId(state.activeApp)) !== String(appRootId(entry.app))) {
          state.breadcrumbs = [];
          state.activeBreadcrumb = null;
        }
        state.activeApp = entry.app;
        state.activeMenuId = String(h.menu_id);
      }
    }
    state.action = h.action || null;
    if (!h.action) {
      state.activeMenuId = null;
      state.activeApp = null;
      state.breadcrumbs = [];
      state.activeBreadcrumb = null;
    }
    const open = (title, act) => {
      state.actionName = title;
      openAction(title, () => ui.openView(h.model,
        (act && act.view_mode) || "list,form,search,kanban,graph,pivot,calendar", [], { hash: h }),
        act && act.icon);
    };
    if (h.action) {
      const actionParams = /^\d+$/.test(String(h.action))
        ? { action_id: h.action, uid: session.uid }
        : { xmlid: h.action, uid: session.uid };
      actions.loadAction(actionParams)
        .then((act) => open((act && act.name) || h.model, act))
        .catch(() => open(h.model));
    } else open(h.model);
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

  function setMenus(raw) {
    state.menus = runtime.MenuTree.normalize(raw);
    menuTree = new runtime.MenuTree(state.menus);
  }
  function appsFromMenus(raw) {
    const flat = runtime.MenuTree.normalize(raw) || {};
    const ids = (flat.root && flat.root.children) || [];
    return ids.map((id) => flat[String(id)]).filter(Boolean).map((n) => ({
      id: n.id, menuId: n.id, name: n.name, xmlid: n.xmlid,
      actionModel: n.actionModel, actionId: n.actionID,
      webIcon: n.webIcon, webIconData: n.webIconData
    }));
  }
  function hydrate(payload) {
    applySessionInfo(payload.session || { uid: payload.uid, generation: payload.generation });
    setMenus(payload.menus);
    state.apps = payload.apps || [];
    shellStore.set("generation", Number(payload.generation) || 0);
    session.generation = state.generation;
    $("status").textContent = "Active";
    if (payload.model) {
      ui.setAppDrawer(false);
      $("apps").hidden = true;
      state.model = payload.model;
      search.setModel(payload.model);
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
      runtime.enrichSearchSpec(search, state.fields);
      actionContainer.setAction(null, state.model);
      controlPanel.update({ model: state.model, mode: "read", title: state.model,
        total: Number(payload.total) || 0 });
    }
    return session.pingVersion().then((reachable) => {
      if (!reachable) {
        enterOffline();
        return null;
      }
      return loadAssets(payload.assets || [], payload).then(() => {
        ui.setAppDrawer(!payload.model);
        chrome.refresh();
        mountIslands(payload);
        ui.registerShellCommands();
        ui.bindHydratedDom();
        const hash = readHash();
        if (payload.model && ["text", "filters", "groupby", "groupby2", "order", "offset", "limit", "aggregate", "domain"]
            .some((key) => hash[key] !== undefined)) {
          restoreSharedSearch(hash);
          ui.renderActiveView(false);
        } else if (!payload.model) {
          applyHash();
        }
        bus.emit("shell:ready", state);
      });
    });
  }

  function boot() {
    if (typeof runtime.observeViewport === "function") {
      runtime.observeViewport(document, (viewport) => {
        shellStore.set("viewportMode", viewport.mode);
        shellStore.set("viewportSize", viewport.size);
        shellStore.set("isSmall", viewport.small);
        shellStore.set("coarsePointer", viewport.coarse);
      }, window);
    }
    const missing = runtime.missingCoreShellSurfaces();
    if (missing.length) {
      const result = renderFallback(missing.join(", "), "missing-core-shell-surfaces");
      notify("Falling back on missing shell surfaces: " + missing.join(", "), "warn");
      return result;
    }
    search.uid = session.uid;
    wasmDomain.load("/web/wasm/domain.wasm");
    const payload = hydrated ? null : readHydration();
    if (payload) {
      hydrated = true;
      hydrate(payload).catch(fail);
      return;
    }
    Promise.all([
      session.load(),
      client.request("/web/bootstrap", { uid: session.uid })
    ]).then(([loadedSession, bootData]) => {
      const sess = loadedSession && loadedSession.raw ? loadedSession.raw : {};
      applySessionInfo(sess);
      state.apps = bootData.apps || [];
      const debug = new URLSearchParams(location.search).get("debug") || "";
      debugMode.isActive = () => Boolean(debug);
      menuService = new runtime.MenuService({
        client: client, storage: localStorage, uid: session.uid, debug: debug,
        bus: bus, debugMode: debugMode, registryHash: session.registryHash,
        sessionStorage: typeof sessionStorage !== "undefined" ? sessionStorage : null,
        actionService: {
          doAction: (actionId, opts) => {
            const options = opts || {};
            return actions.loadAction({ action_id: actionId })
              .then((act) => actions.doAction(act, options))
              .then(() => {
                if (typeof options.onActionReady === "function") options.onActionReady();
              });
          }
        }
      });
      bus.on("MENUS:APP-CHANGED", (payload) => {
        if (payload && (payload.reason === "background" || payload.reason === "reload")
            && menuService && menuService.menus) {
          setMenus(menuService.menus);
          state.apps = appsFromMenus(menuService.menus);
        }
        chrome.refresh();
      });
      return menuService.load()
        .then((tree) => tree.raw)
        .catch(() => bootData.menus)
        .then((rawMenus) => {
          setMenus(rawMenus);
          shellStore.set("generation", bootData.generation || sess.generation || 0);
          session.generation = state.generation;
          $("status").textContent = "Active";
          if (typeof session.pingVersion === "function") session.pingVersion().catch(() => {});
          return loadAssets(bootData.assets, bootData).then(() => {
            ui.setAppDrawer(true);
            $("apps").hidden = false;
            chrome.refresh();
            ui.registerShellCommands();
            bus.emit("shell:ready", state);
            applyHash();
          });
        });
    }).catch((e) => {
      enterOffline();
      fail(e);
    });
  }

  boot();
export {};
