import * as sdk from "../sdk/index.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  const REGISTRY_BY_KIND = {
    widget: () => runtime.widgetRegistry,
    widgets: () => runtime.widgetRegistry,
    field: () => runtime.widgetRegistry,
    fields: () => runtime.widgetRegistry,
    field_component: () => runtime.fieldComponentRegistry,
    fieldComponent: () => runtime.fieldComponentRegistry,
    field_components: () => runtime.fieldComponentRegistry,
    fieldComponents: () => runtime.fieldComponentRegistry,
    view: () => runtime.viewRegistry,
    views: () => runtime.viewRegistry,
    action: () => runtime.actionRegistry,
    actions: () => runtime.actionRegistry,
    view_widget: () => runtime.viewWidgetRegistry,
    viewWidget: () => runtime.viewWidgetRegistry,
    view_widgets: () => runtime.viewWidgetRegistry,
    form_compiler: () => runtime.formCompilerRegistry,
    form_compilers: () => runtime.formCompilerRegistry,
    error_handler: () => runtime.errorHandlerRegistry,
    errorHandler: () => runtime.errorHandlerRegistry,
    formatter: () => runtime.formatterRegistry,
    formatters: () => runtime.formatterRegistry,
    cog_menu: () => runtime.cogRegistry,
    cogMenu: () => runtime.cogRegistry,
    favorite_menu: () => sdk.registry.category("favoriteMenu"),
    favoriteMenu: () => sdk.registry.category("favoriteMenu")
  };

  function dispatchRegister(kind, name, value, options) {
    if (typeof name !== "string" || !name || value === undefined || value === null) return false;
    if (kind === "shell" || kind === "shell_surface" || kind === "surface")
      return runtime.registerShellSurface(name, value, options);
    if ((kind === "view" || kind === "views") && typeof value === "object"
        && value !== null && (typeof value.Controller === "function" || typeof value.type === "string")) {
      runtime.registerViewDescription(name, value, options);
      return true;
    }
    if ((kind === "renderer" || kind === "renderers") && typeof value === "function") {
      const views = sdk.registry.category("views");
      const descr = views.get(name, null);
      if (!descr || typeof descr !== "object") return false;
      views.add(name, Object.assign({}, descr, { Renderer: value }),
        Object.assign({}, options, { force: true }));
      return true;
    }
    if (kind === "action_handler" || kind === "action_handlers" || kind === "actionHandler")
      return sdk.registry.category("action_handlers").add(name, value, options), true;
    if ((kind === "systray" || kind === "systrays") && typeof value === "object")
      sdk.registry.category("systray").add(name, value, options);
    if ((kind === "user_menu_item" || kind === "user_menuitems") && typeof value === "function")
      sdk.registry.category("user_menuitems").add(name, value, options);
    const registry = REGISTRY_BY_KIND[kind] && REGISTRY_BY_KIND[kind]();
    if (!registry) return false;
    registry.add(name, value, options);
    return true;
  }

  /** Installs the addon extension bridge on window.jodooBridge with queued-call flush. */
  function installAddonBridge(target, services) {
    const host = target || window;
    const svc = services || {};
    const bus = svc.bus || new sdk.EventBus();
    const actions = svc.actions || null;
    const client = svc.client || null;
    const existing = host.jodooBridge || {};

    const api = {
      version: "1.0.0.0.0",
      _ready: true,
      get runtime() { return runtime; },
      register: dispatchRegister,
      registerField: (name, value, options) => dispatchRegister("field", name, value, options),
      registerWidget: (name, value, options) => dispatchRegister("widget", name, value, options),
      registerFieldComponent: (name, value, options) =>
        dispatchRegister("field_component", name, value, options),
      registerView: (name, value, options) => dispatchRegister("view", name, value, options),
      registerRenderer: (name, value, options) => dispatchRegister("renderer", name, value, options),
      registerAction: (name, value, options) => dispatchRegister("action", name, value, options),
      registerViewWidget: (name, value, options) => dispatchRegister("view_widget", name, value, options),
      registerActionHandler: (name, value, options) =>
        dispatchRegister("action_handler", name, value, options),
      registerFormCompiler: (name, value, options) =>
        dispatchRegister("form_compiler", name, value, options),
      registerErrorHandler: (name, value, options) => dispatchRegister("error_handler", name, value, options),
      registerFormatter: (name, value, options) => dispatchRegister("formatter", name, value, options),
      registerSystray: (name, entry, options) => dispatchRegister("systray", name, entry, options),
      registerUserMenuItem: (name, factory, options) =>
        dispatchRegister("user_menuitems", name, factory, options),
      systray: sdk.registry.category("systray"),
      userMenuItems: sdk.registry.category("user_menuitems"),
      registerShellSurface: (id, entry, options) => runtime.registerShellSurface(id, entry, options),
      shell: {
        surfaces: runtime.SHELL_SURFACES,
        coreSurfaces: runtime.CORE_SHELL_SURFACES,
        registry: runtime.shellSurfaceRegistry,
        register: runtime.registerShellSurface,
        remove: runtime.removeShellSurface,
        resolve: runtime.resolveSurface,
        has: runtime.isShellSurfaceImplemented,
        missingCore: runtime.missingCoreShellSurfaces,
        resolveViewSurface: runtime.resolveViewSurface,
        resolveClientActionSurface: runtime.resolveClientActionSurface,
        fallbackToNative: (request) => runtime.handoffToFallback(request),
        buildFallbackUrl: (request) => runtime.buildFallbackUrl(request)
      },
      onBusEvent: (name, handler) => bus.on(name, handler),
      emitBusEvent: (name, payload) => bus.emit(name, payload),
      action: {
        doAction: (action) => actions ? actions.doAction(action) : Promise.resolve(null),
        loadAction: (params) => actions ? actions.loadAction(params) : Promise.resolve(null),
        registerActionHandler: (type, handler) => actions ? actions.registerActionHandler(type, handler) : null,
        unregisterActionHandler: (type) => actions ? actions.handlers.delete(type) : false,
        doActionButton(params) {
          const p = params || {};
          if (!client || !p.model || !p.method)
            return Promise.reject(new Error("doActionButton requires model and method"));
          return client.callKw(p.model, p.method, [p.active_ids || [], p.args || []],
            { context: p.context || {} });
        },
        get currentAction() { return actions ? actions.currentAction : null; },
        get breadcrumbs() { return actions ? actions.breadcrumbs : []; }
      }
    };
    const bridge = Object.assign({}, existing, api);
    const queue = Array.isArray(existing._queue) ? existing._queue : [];
    for (const entry of queue) {
      try {
        if (entry && entry.kind === "register" && Array.isArray(entry.args))
          dispatchRegister.apply(null, entry.args);
        else if (entry && entry.kind === "bus" && Array.isArray(entry.args)
            && typeof entry.args[1] === "function")
          bus.on(entry.args[0], entry.args[1]);
      } catch (e) { /* a malformed queued extension must never block startup */ }
    }
    bridge._queue = [];
    host.jodooBridge = bridge;
    if (host.odoo && typeof host.odoo === "object") host.odoo.webclient = bridge;
    return bridge;
  }

  runtime.installAddonBridge = installAddonBridge;
  runtime.dispatchRegister = dispatchRegister;
export { installAddonBridge, dispatchRegister };
