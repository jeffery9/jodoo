import * as sdk from "../sdk/index.js";
import { Component } from "./component.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** OWS view Controller identity: stable patch target for all built-in and custom views. */
  class Controller extends Component {
    constructor(props, env) {
      super(props, env);
      this.viewType = this.constructor.viewType || (props && props.viewType) || "";
      this.renderToken = 0;
    }

    get model() { return this.props.model; }
    get store() { return this.props.store || this.props.state; }
    get gate() { return this.props.gate || null; }
    get fields() { return this.props.fields || {}; }
    get ir() { return this.props.ir || {}; }
    get search() { return this.props.search; }
    get names() { return this.props.names; }
    get client() { return this.props.client; }
    get dataset() { return this.props.dataset; }
    get sdk() { return sdk; }

    /** §10.4.5 view state profiles: local state export and isolated leave guard. */
    _viewStateRecorder() {
      const props = this.props || {};
      const manager = this._viewStateManager();
      const isDialog = Boolean(props.dialog);
      const recorder = isDialog ? { dialog: true } : undefined;
      const local = props.localState || {};
      const resId = this.resId != null ? this.resId
        : (this.record ? this.record.id : (props.resId != null ? props.resId : local.resId));
      const profile = manager && typeof manager.exportViewProfile === "function"
        ? manager.exportViewProfile(props.viewType || this.viewType || "", {
          modelState: local.modelState,
          activeNotebookPages: local.activeNotebookPages,
          rendererScrollPositions: local.rendererScrollPositions,
          activeBars: local.activeBars,
          columnScrollTops: local.columnScrollTops,
          scrollLeft: local.scrollLeft,
          exportedState: local.exportedState,
          scroll: local.scroll
        }, { resId: resId })
        : {};
      return [
        ["__getLocalState__", () => {
          const out = Object.assign({}, profile);
          for (const key of Object.keys(out)) if (out[key] === undefined) delete out[key];
          return out;
        }, recorder],
        ["__beforeLeave__", (action, options) => {
          if (options && options.forceLeave) return true;
          return !(this.record && this.record.isDirty);
        }, recorder]
      ];
    }

    fieldLabel(name) {
      const meta = this.fields[name] || {};
      return meta.string || name;
    }
    visibleFieldNames() { return Object.keys(this.fields).filter((k) => k !== "id"); }
    irFieldNames(viewType) {
      const ir = this.props.irByType ? this.props.irByType[viewType || this.viewType] : this.ir;
      if (!ir) return null;
      const names = sdk.ArchCompiler.fields(ir).filter((n) => n !== "id" && this.fields[n]);
      return names.length ? Array.from(new Set(names)) : null;
    }
    modifierEnv(record) {
      return { uid: this.service("session").uid,
        active_id: record ? record.id : null, model: this.model };
    }
    activeDomain() { return sdk.Domain.toRPC(sdk.Domain.parse(this.props.domain || [])); }
    aggregateOptions() {
      const out = [{ value: "__count", label: "Count" }];
      for (const [name, meta] of Object.entries(this.fields))
        if (meta.type === "integer" || meta.type === "float")
          for (const op of ["sum", "avg"])
            out.push({ value: op + ":" + name, label: (meta.string || name) + " (" + op + ")" });
      return out;
    }
    aggregateSpec() {
      const a = this.search ? this.search.aggregate : "__count";
      const index = a.indexOf(":");
      return index < 0 ? [] : [a.slice(index + 1) + ":" + a.slice(0, index)];
    }
    aggregateValue(row) {
      const a = this.search ? this.search.aggregate : "__count";
      const index = a.indexOf(":");
      return index < 0 ? row.__count : row[a.slice(index + 1) + ":" + a.slice(0, index)];
    }
    /** §10.4 semantic.active_actions: arch root flags default to allowed. */
    activeActions() {
      if (this.props && this.props.activeActions) return this.props.activeActions;
      return sdk.ArchCompiler.activeActions(this.ir);
    }
    visibleButtons(viewType, record) {
      const buttons = sdk.ArchCompiler.buttons(
        this.props.irByType ? this.props.irByType[viewType] : this.ir, viewType);
      return buttons.filter((b) => !b.modifiers
        || !sdk.Modifier.evaluate(b.modifiers, record || {}, this.modifierEnv(record || null)).invisible);
    }
    /** Declarative button descriptor consumed by QWeb view templates. */
    buttonDescriptor(btn, id) {
      if (!btn || typeof btn !== "object") return null;
      const ids = id === undefined ? null : (id == null ? "[]" : "[" + Number(id) + "]");
      const special = btn.special || (btn.type === "special" ? "cancel" : "");
      const hasClickParams = Boolean(special || btn.name || btn.buttonType || btn.action);
      const descriptor = {
        cls: "object-button " + (btn.cls || ""),
        icon: runtime.markSafe(runtime.iconHtml(btn.icon, "")),
        label: special === "cancel" ? "Discard"
          : (btn.string !== undefined && btn.string !== null && btn.string !== ""
            ? String(btn.string) : ""),
        disabled: Boolean(btn.disabled || !hasClickParams),
        ids: ids
      };
      if (special) descriptor.special = special;
      if (btn.type === "url") {
        const url = safeButtonUrl(btn.url);
        if (!url) return null;
        descriptor.action = "url-button";
        descriptor.url = url;
        descriptor.target = String(btn.target || "_blank");
      } else {
        descriptor.action = "object-button";
        descriptor.objectButton = btn.name == null ? "" : String(btn.name);
        if (btn.type) descriptor.buttonType = String(btn.type);
        if (btn.action) descriptor.buttonAction = String(btn.action);
      }
      return descriptor;
    }
    buttonDescriptors(viewType, record) {
      const id = record && record.id !== undefined ? record.id : (record == null ? null : record);
      return this.visibleButtons(viewType, record)
        .map((btn) => this.buttonDescriptor(btn, id))
        .filter(Boolean);
    }
    buttonElement(btn, id) {
      if (!btn || typeof btn !== "object") return null;
      const ids = id === undefined ? null : (id == null ? "[]" : "[" + Number(id) + "]");
      const special = btn.special || (btn.type === "special" ? "cancel" : "");
      const hasClickParams = Boolean(special || btn.name || btn.buttonType || btn.action);
      const button = runtime.dom.create("button", { type: "button",
        class: "object-button " + (btn.cls || "") });
      if (btn.disabled || !hasClickParams) button.disabled = true;
      if (special) button.setAttribute("data-special", special);
      if (special === "cancel") {
        button.setAttribute("data-action", "discard");
        button.appendChild(runtime.dom.text("Discard"));
        return button;
      }
      if (btn.type === "url") {
        const url = safeButtonUrl(btn.url);
        if (!url) return null;
        button.setAttribute("data-action", "url-button");
        button.setAttribute("data-url", url);
        button.setAttribute("data-target", String(btn.target || "_blank"));
      } else {
        button.setAttribute("data-action", "object-button");
        button.setAttribute("data-object-button", btn.name == null ? "" : String(btn.name));
      if (btn.type) button.setAttribute("data-button-type", String(btn.type));
      if (btn.action) button.setAttribute("data-button-action", String(btn.action));
      if (btn.context) button.setAttribute("data-button-context", String(btn.context));
    }
      if (ids !== null) button.setAttribute("data-ids", ids);
      const icon = runtime.iconElement ? runtime.iconElement(btn.icon) : null;
      if (icon) button.appendChild(icon);
      if (btn.string !== undefined && btn.string !== null && btn.string !== "")
        button.appendChild(runtime.dom.text(btn.string));
      return button;
    }
    selectedIds(container) {
      return Array.from(container.querySelectorAll("input[data-id]"))
        .filter((el) => !!el.checked)
        .map((el) => Number(el.dataset.id));
    }
    invokeObjectButton(el, batchIds, closeModal) {
      const now = typeof Date === "undefined" ? 0 : Date.now();
      if (el._jodooLastClick != null && now - el._jodooLastClick < 250)
        return Promise.resolve(null);
      el._jodooLastClick = now;
      if (el.dataset && el.dataset.special === "cancel") {
        if (typeof this.props.onDiscard === "function") return Promise.resolve(this.props.onDiscard());
        const discard = this.el && this.el.querySelector("[data-action='discard']");
        if (discard && typeof discard.click === "function") discard.click();
        return Promise.resolve(null);
      }
      const ids = el.hasAttribute("data-ids")
        ? JSON.parse(el.dataset.ids || "[]") : (batchIds || []);
      const name = el.dataset.objectButton;
      if (el.dataset.buttonType === "action") {
        const act = el.dataset.buttonAction;
        if (act && this.props.openAction) this.props.openAction(act, ids);
        else this.notify("Action button " + name + " has no action", "warn");
        return Promise.resolve();
      }
      const baseContext = this.search ? this.search.context : {};
      const evalEnv = Object.assign({}, baseContext, {
        active_id: ids.length === 1 ? ids[0] : false,
        active_ids: ids,
        active_model: this.model,
        record: this.record ? this.record.data : {}
      });
      let context = Object.assign({}, baseContext);
      const rawContext = el.dataset && el.dataset.buttonContext;
      if (rawContext) {
        try {
          const extra = sdk.Expression.evaluate(sdk.Expression.parse(rawContext), evalEnv);
          if (extra && typeof extra === "object") context = Object.assign(context, extra);
        } catch (e) {
          this.notify("Invalid button context: " + rawContext, "warn");
          return Promise.resolve(null);
        }
      }
      const buttonCall = typeof this.dataset.callButton === "function"
        ? this.dataset.callButton(this.model, name, [ids], { context: context })
        : this.dataset.callKw(this.model, name, [ids], { context: context });
      return buttonCall.then((result) => {
        if (closeModal) closeModal.hidden = true;
        if (result && typeof result === "object" && typeof result.type === "string"
            && this.props.openAction) {
          this.props.openAction(result, ids);
          return result;
        }
        this.notify(name + " executed", "ok");
        if (this.model === "ir.module.module" && /^button_immediate_/.test(name)
            && typeof window !== "undefined" && window.location
            && typeof window.location.reload === "function") {
          window.location.reload();
          return result;
        }
        this.refreshActiveView();
        return result;
      }).catch((err) => this.notify(err && err.message ? err.message : err, "error"));
    }
    invokeUrlButton(el) {
      const url = safeButtonUrl(el.dataset.url);
      if (!url) { this.notify("Unsafe URL button", "error"); return; }
      if (typeof window === "undefined") return;
      if (el.dataset.target === "_self") window.location.assign(url);
      else window.open(url, "_blank", "noopener,noreferrer");
    }
    bindObjectButtons(container, closeModal, batchIds) {
      container.querySelectorAll("button[data-object-button], button[data-action='url-button']")
        .forEach((el) => {
          el.addEventListener("click", (e) => {
            e.stopPropagation();
            if (el.dataset.action === "url-button") this.invokeUrlButton(el);
            else this.invokeObjectButton(el, batchIds, closeModal);
          });
        });
    }
    refreshActiveView() {
      if (typeof this.props.renderActiveView === "function") this.props.renderActiveView();
    }
    isCurrentToken(token) {
      if (token === undefined) return true;
      if (this.gate && typeof this.gate.isCurrent === "function")
        return this.gate.isCurrent("view", token) && token === this.renderToken;
      return token === this.renderToken;
    }

    refreshRecords(token) {
      let cols = this.irFieldNames(this.viewType) || this.visibleFieldNames().slice(0, 8);
      if (this.fields.active && cols.indexOf("active") < 0) cols = cols.concat(["active"]);
      return this.dataset.searchRead(this.model, this.activeDomain(), cols,
        this.search ? this.search.order : "", this.search ? this.search.limit : 20,
        this.search ? this.search.offset : 0).then((data) => {
        if (!this.isCurrentToken(token)) return null;
        const store = this.store;
        const records = data.records || [];
        writeStore(store, { records: records, total: data.total || 0 });
        const relational = new Map();
        for (const [name, meta] of Object.entries(this.fields)) {
          if (meta.type !== "many2one" || !meta.comodel) continue;
          for (const row of records) {
            const id = Number(row[name]);
            if (!Number.isSafeInteger(id) || id <= 0) continue;
            if (!relational.has(meta.comodel)) relational.set(meta.comodel, []);
            relational.get(meta.comodel).push(id);
          }
        }
        const jobs = [];
        for (const [model, ids] of relational.entries())
          jobs.push(this.names.load(model, ids).catch(() => null));
        return Promise.all(jobs).then(() => this.isCurrentToken(token) ? data : null);
      });
    }
    formatValue(field, value) {
      return this.names.format(this.model, value, this.fields[field]);
    }
  }

  const ViewComponent = Controller;

  /** JWC-VIEW-009: orthogonal view-type families; unknown types default to record. */
  const VIEW_TYPE_FAMILIES = Object.freeze({
    form: "record", list: "record", kanban: "record", calendar: "record",
    grid: "record", gantt: "record", hierarchy: "record",
    graph: "aggregate", pivot: "aggregate", cohort: "aggregate",
    search: "auxiliary", card: "technical", qweb: "technical"
  });
  function viewTypeFamily(type) {
    return Object.prototype.hasOwnProperty.call(VIEW_TYPE_FAMILIES, type)
      ? VIEW_TYPE_FAMILIES[type] : "record";
  }

  function safeButtonUrl(url) {
    if (typeof url !== "string") return null;
    const trimmed = url.trim();
    return /^(https?:\/\/|\/)/i.test(trimmed) && !/^\/\//.test(trimmed) ? trimmed : null;
  }

  function writeStore(store, patch) {
    if (store && typeof store.patch === "function") return store.patch(patch);
    return Object.assign(store || {}, patch);
  }

  /* -------------------------------------------------------------------------
   * OWS §6 View System: identity-bearing View -> descriptor -> Controller ->
   * fixed WithSearch stack. Presentation stays replaceable; addressing points
   * (classes, js_class keys, descr.props() chain) are preserved for addons.
   * ------------------------------------------------------------------------- */
  const viewsRegistry = sdk.registry.category("views");

  /** Base arch parser for custom view descriptions (OWS §11 ArchParser). */
  class ArchParser {
    parse(arch, relatedModels, resModel) {
      return { arch: arch, relatedModels: relatedModels || {}, resModel: resModel };
    }
  }

  /** Presentation base class; safe to replace without touching view identity. */
  class Renderer extends Component {}

  /** Fixed search layer component composing the descriptor's Controller. */
  class WithSearch extends Component {
    static get viewType() { return "with-search"; }
    static get template() { return "web.WithSearch"; }

    /** §10.4.5 derived context and orderBy recorders installed in the search sub-env. */
    _viewStateRecorder() {
      const search = this.props && this.props.search;
      const subEnv = this.env || {};
      return [
        ["__getContext__", () => {
          const base = typeof subEnv.getSearchContext === "function"
            ? subEnv.getSearchContext() : (search && search.context ? search.context : {});
          const out = {};
          for (const [key, value] of Object.entries(base || {}))
            if (!/^search(?:_panel)?_default_/.test(key)) out[key] = value;
          return out;
        }],
        ["__getOrderBy__", () => {
          const order = typeof subEnv.getSearchOrderBy === "function"
            ? subEnv.getSearchOrderBy() : (search && search.order ? search.order : "");
          return order ? { orderBy: order } : {};
        }]
      ];
    }
  }

  const CONTEXT_ROOT_FLAGS = ["create", "edit", "delete", "group_create",
    "group_delete", "group_edit"];
  const DEFAULT_SEARCH_MENU_TYPES = ["filter", "groupBy", "favorite"];

  function rootArchAttrs(arch) {
    const out = {};
    if (typeof arch !== "string") return out;
    const open = arch.match(/^\s*<[A-Za-z][^>]*>/);
    if (!open) return out;
    const re = /([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(?:"([^"]*)"|'([^']*)')/g;
    let match;
    while ((match = re.exec(open[0])) !== null)
      out[match[1]] = match[2] !== undefined ? match[2] : match[3];
    return out;
  }

  /** JWC-VIEW-002: false context action flags become zero-valued arch root attributes. */
  function applyContextRootFlags(arch, context) {
    if (typeof arch !== "string" || !context) return arch;
    const attrs = rootArchAttrs(arch);
    const extra = [];
    for (const flag of CONTEXT_ROOT_FLAGS)
      if (context[flag] === false && !(flag in attrs)) extra.push(flag + '="0"');
    if (!extra.length) return arch;
    return arch.replace(/^(\s*<[A-Za-z][^>]*?)(\s*\/?>)/, "$1 " + extra.join(" ") + "$2");
  }

  function evaluateSample(value) {
    if (value === undefined || value === null || value === false) return false;
    if (typeof value === "boolean") return value;
    const text = String(value).trim().toLowerCase();
    return text !== "" && text !== "0" && text !== "false" && text !== "none";
  }

  function resolveLazyBundle(env) {
    const dark = env && typeof env.isDarkTheme === "function"
      ? env.isDarkTheme() : env && env.colorScheme === "dark";
    return dark ? "web.assets_backend_lazy_dark" : "web.assets_backend_lazy";
  }

  function archJsClass(arch) {
    const match = String(arch || "").match(/<[^>]*\bjs_class\s*=\s*["']([^"']+)["']/);
    return match ? match[1] : null;
  }

  /** JWC-VIEW-002: props(genericProps, view) calls the description's registered ArchParser. */
  function archInfoFromParser(viewProps, descr) {
    if (!viewProps || typeof viewProps.arch !== "string" || !viewProps.arch.trim()) return null;
    const Parser = descr && descr.ArchParser;
    if (typeof Parser !== "function") return null;
    const parser = new Parser();
    if (!parser || typeof parser.parse !== "function") return null;
    const related = viewProps.relatedModels || viewProps.models || {};
    return parser.parse(viewProps.arch, related, viewProps.resModel);
  }

  function defaultViewProps(viewProps, descr, config) {
    void config;
    let archInfo = null;
    try { archInfo = archInfoFromParser(viewProps, descr); }
    catch (e) { archInfo = null; }
    if (archInfo === null && viewProps && typeof viewProps.arch === "string"
        && viewProps.arch.trim()) {
      try { archInfo = sdk.ArchCompiler.compile(viewProps.arch, null); }
      catch (e) { archInfo = null; }
    }
    return Object.assign({}, viewProps, {
      archInfo: archInfo !== null ? archInfo : { type: descr.type }
    });
  }

  function wrapViewRegistry(type) {
    const Ctor = runtime.viewRegistry.find(type);
    if (typeof Ctor !== "function") return null;
    return {
      type: type,
      Controller: Ctor,
      ArchParser: ArchParser,
      props: defaultViewProps
    };
  }

  /** Registers a full OWS view description under its js_class key and type alias. */
  function registerViewDescription(key, description, options) {
    const descr = description || {};
    const opt = options || {};
    const type = descr.type || key;
    if (typeof type !== "string" || !type)
      throw new Error("view description requires a type");
    if (typeof descr.Controller !== "function")
      throw new Error("view description requires a Controller");
    descr.type = type;
    if (key && key !== type) viewsRegistry.add(key, descr, { force: true });
    viewsRegistry.add(type, descr, { force: true });
    runtime.viewRegistry.add(type, descr.Controller,
      { force: true, sequence: Number.isFinite(opt.sequence) ? opt.sequence : 50 });
    return descr;
  }

  /** Resolves a view description by js_class first, then by view type. */
  function resolveViewDescription(propsOrType) {
    const props = typeof propsOrType === "string" ? { type: propsOrType } : (propsOrType || {});
    const type = props.type;
    const jsClass = props.js_class || archJsClass(props.arch);
    if (jsClass && viewsRegistry.contains(jsClass)) return viewsRegistry.get(jsClass);
    if (type && viewsRegistry.contains(type)) return viewsRegistry.get(type);
    const wrapped = type ? wrapViewRegistry(type) : null;
    if (wrapped) viewsRegistry.add(type, wrapped, { force: true });
    return wrapped;
  }

  /** OWS §13.1 view_description projection of a get_views / load_views payload. */
  function normalizeViewDescription(data) {
    const raw = data || {};
    const views = Object.create(null);
    const relatedModels = Object.assign({}, raw.relatedModels || raw.models || {});
    for (const [type, desc] of Object.entries(raw.views || {})) {
      const view = Object.assign({}, desc || {});
      // JWC-VIEW-003: pop descriptor models and aggregate into the models map.
      if (view.models && typeof view.models === "object") {
        for (const [model, fields] of Object.entries(view.models)) {
          if (!(model in relatedModels)) relatedModels[model] = fields;
          else if (Array.isArray(fields) && !Array.isArray(relatedModels[model]))
            relatedModels[model] = fields;
        }
        delete view.models;
      }
      delete view.model;
      if (view.toolbar !== undefined) {
        view.actionMenus = view.toolbar;
        delete view.toolbar;
      }
      if (view.irFilters === undefined && view.filters !== undefined)
        view.irFilters = view.filters;
      delete view.filters;
      views[type] = view;
    }
    if (raw.toolbar && typeof raw.toolbar === "object") {
      for (const [type, toolbar] of Object.entries(raw.toolbar))
        if (views[type] && views[type].actionMenus === undefined) views[type].actionMenus = toolbar;
    }
    if (raw.filters && views.search && views.search.irFilters === undefined)
      views.search.irFilters = raw.filters;
    const fields = raw.fields || {};
    if (!Object.keys(fields).length && raw.models && typeof raw.models === "object") {
      for (const entry of Object.values(raw.models))
        if (entry && entry.fields && typeof entry.fields === "object") {
          Object.assign(fields, entry.fields);
          break;
        }
    }
    return {
      fields: fields,
      relatedModels: relatedModels,
      views: views
    };
  }

  /** OWS View: setup validation, willStart loading, prop-change reload and descriptor chain. */
  class View {
    constructor(props, env) {
      this.loadCount = 0;
      this.descr = null;
      this.controller = null;
      this.withSearch = null;
      this.setup(props || {}, env || {});
    }

    setup(props, env) {
      if (!props || typeof props.resModel !== "string" || !props.resModel)
        throw new Error('View props should have a "resModel" key');
      if (typeof props.type !== "string" || !props.type)
        throw new Error('View props should have a "type" key');
      if ((props.arch && !props.fields) || (!props.arch && props.fields))
        throw new Error('"arch" and "fields" props must be given together');
      if ((props.searchViewArch && !props.searchViewFields) || (!props.searchViewArch && props.searchViewFields))
        throw new Error('"searchViewArch" and "searchViewFields" props must be given together');
      this.props = props;
      this.env = env || {};
    }

    /** WCR-VIEW-002: initial view loading happens in willStart via loadView(props). */
    willStart() { return this.loadView(this.props); }

    /** WCR-VIEW-004/005/006: descriptor props hook, descr.Controller and fixed WithSearch. */
    loadView(props) {
      const jsClass = props && (props.js_class || archJsClass(props.arch));
      let descr = jsClass && !viewsRegistry.contains(jsClass)
        ? null : resolveViewDescription(props);
      if (!descr && jsClass && !this._lazyLoaded) {
        this._lazyLoaded = true;
        const loader = this.env && this.env.loadLazyBundle;
        if (typeof loader === "function")
          return Promise.resolve(loader(resolveLazyBundle(this.env), jsClass))
            .then(() => this._loadResolvedView(props, resolveViewDescription(props)));
      }
      return this._loadResolvedView(props, descr);
    }

    _loadResolvedView(props, descr) {
      if (!descr || typeof descr.Controller !== "function")
        throw new Error("unknown view type: " + (props && props.type));
      const config = (this.env && this.env.config) || {};
      const context = (props && props.context) || {};
      const generic = Object.assign({}, props, {
        arch: applyContextRootFlags(props && props.arch, context)
      });
      const viewProps = typeof descr.props === "function"
        ? descr.props(generic, descr, config)
        : generic;
      const rootAttrs = rootArchAttrs(viewProps.arch);
      const dialogSize = rootAttrs.dialog_size || config.dialog_size;
      if (dialogSize && this.env && typeof this.env.setDialogSize === "function")
        this.env.setDialogSize(dialogSize);
      const sample = viewProps.sample !== undefined ? viewProps.sample
        : (rootAttrs.sample !== undefined ? rootAttrs.sample : context.sample);
      viewProps.useSampleModel = evaluateSample(sample);
      const archInfoAttrs = viewProps.archInfo && viewProps.archInfo.attrs;
      const defaultGroupBy = rootAttrs.default_group_by
        || (archInfoAttrs && archInfoAttrs.default_group_by) || "";
      const groupList = defaultGroupBy.split(",").map((s) => s.trim()).filter(Boolean);
      if (groupList.length) {
        viewProps.defaultGroupBy = groupList;
        viewProps.searchProps = Object.assign({}, viewProps.searchProps,
          { defaultGroupBy: defaultGroupBy });
      }
      viewProps.display = Object.assign({}, descr.display || {}, viewProps.display || {});
      viewProps.searchMenuTypes = viewProps.searchMenuTypes || descr.searchMenuTypes
        || DEFAULT_SEARCH_MENU_TYPES.slice();
      if (viewProps.hideCustomGroupBy === undefined)
        viewProps.hideCustomGroupBy = descr.hideCustomGroupBy === true;
      if (viewProps.canOrderByCount === undefined)
        viewProps.canOrderByCount = descr.canOrderByCount === true;
      const Ctor = descr.Controller;
      this.descr = descr;
      this.controllerProps = viewProps;
      this.controller = new Ctor(viewProps, this.env);
      const subEnv = Object.create(this.env || {});
      const resolveSearch = () => {
        const env = this.env || {};
        if (env.search) return env.search;
        if (env.services && typeof env.services.get === "function")
          return env.services.get("search");
        return null;
      };
      subEnv.getSearchContext = () => {
        const s = resolveSearch();
        return (s && s.context) || {};
      };
      subEnv.getSearchOrderBy = () => {
        const s = resolveSearch();
        return (s && s.order) || "";
      };
      this.withSearch = new WithSearch(Object.assign({}, viewProps, { descr: descr }), subEnv);
      this.withSearch.add(this.controller, "controller");
      this.loadCount++;
      return Promise.resolve(descr);
    }

    /** WCR-VIEW-003: reload only on arch, type or resModel changes, never for search keys. */
    updateProps(nextProps) {
      const prev = this.props || {};
      const next = nextProps || {};
      if (prev.arch !== next.arch || prev.type !== next.type || prev.resModel !== next.resModel) {
        this.setup(next, this.env);
        return this.willStart();
      }
      this.props = next;
      if (this.withSearch) this.withSearch.updateProps(next);
      return Promise.resolve(this.descr);
    }

    mount(container) {
      if (!this.withSearch) {
        const started = this.willStart();
        if (!this.withSearch && started && typeof started.then === "function")
          return started.then(() => {
            if (this.withSearch) this.withSearch.mount(container);
            return this;
          });
      }
      if (this.withSearch) this.withSearch.mount(container);
      return this;
    }
    unmount() {
      if (this.withSearch) this.withSearch.unmount();
      this.withSearch = null;
      this.controller = null;
      return this;
    }
    get current() { return this.controller; }
  }

  /** Builds and mounts view components through the canonical OWS view stack. */
  class ViewBuilder {
    constructor(env, gate) {
      this.env = env;
      let serviceGate = null;
      if (env && typeof env.has === "function" && env.has("gate"))
        serviceGate = env.get("gate");
      this.gate = gate || serviceGate || null;
      this.currentView = null;
      this.currentOWSView = null;
      this.token = 0;
    }
    register(type, ComponentClass, options) {
      runtime.viewRegistry.add(type, ComponentClass, options);
      registerViewDescription(type, { type: type, Controller: ComponentClass }, options);
      return this;
    }
    available() { return runtime.viewRegistry.keys(); }
    isCurrent(token) {
      if (this.gate && typeof this.gate.isCurrent === "function")
        return token === this.token && this.gate.isCurrent("view", token);
      return token === this.token && this.currentView !== null;
    }
    nextToken() {
      this.token = this.gate && typeof this.gate.next === "function"
        ? this.gate.next("view") : this.token + 1;
      return this.token;
    }
    build(type, context) {
      const descr = resolveViewDescription(type);
      const Ctor = descr && descr.Controller;
      if (typeof Ctor !== "function") throw new Error("unknown view type: " + type);
      const props = Object.assign({}, context || {}, {
        env: this.env, viewType: type, builder: this, gate: this.gate
      });
      const incoming = props.state || {};
      props.store = props.store || (incoming instanceof runtime.ViewStore
        ? incoming
        : new runtime.ViewStore({
          records: incoming.records || [],
          total: incoming.total || 0,
          expandedGroups: incoming.expandedGroups || new Set(),
          calendarMonth: incoming.calendarMonth || null
        }));
      props.state = props.store.data || props.store;
      return new Ctor(props, this.env);
    }
    mount(type, context, container) {
      this.destroy();
      const token = this.nextToken();
      const ctx = context || {};
      if (!ctx.model && !ctx.resModel) {
        const legacy = this.build(type, ctx);
        legacy.renderToken = token;
        this.currentView = legacy;
        legacy.mount(container);
        return legacy;
      }
      const known = ctx.views || {};
      const arch = known[type] && typeof known[type].arch === "string"
        ? known[type].arch : "";
      const search = known.search;
      const searchArch = search && typeof search.arch === "string" ? search.arch : undefined;
      const viewState = ctx.viewState || (this.env && this.env.viewState) || null;
      const exported = viewState ? viewState.exportedState : null;
      const viewProps = Object.assign({}, ctx, {
        resModel: ctx.model,
        type: type,
        viewType: type,
        arch: arch || "<" + type + "/>",
        fields: ctx.fields || {},
        searchViewArch: searchArch || undefined,
        searchViewFields: searchArch ? (ctx.fields || {}) : undefined,
        js_class: archJsClass(arch) || undefined,
        env: this.env,
        builder: this,
        gate: this.gate,
        viewState: viewState,
        localState: exported,
        globalState: viewState ? viewState.globalState : null
      });
      const view = new View(viewProps, this.env);
      const started = view.willStart();
      const finish = () => {
        if (token !== this.token) return null;
        const instance = view.controller;
        if (!instance) return null;
        instance.renderToken = token;
        view.mount(container);
        this.currentView = instance;
        this.currentOWSView = view;
        return instance;
      };
      if (view.controller) return finish();
      return Promise.resolve(started).then(finish);
    }
    destroy() {
      if (this.currentOWSView) this.currentOWSView.unmount();
      else if (this.currentView) this.currentView.unmount();
      this.currentView = null;
      this.currentOWSView = null;
      this.nextToken();
    }
    current() { return this.currentView; }
  }

  for (const type of ["search", "list", "form", "kanban", "graph", "pivot", "calendar", "dashboard"]) {
    const descr = wrapViewRegistry(type);
    if (descr) registerViewDescription(type, descr);
  }

  if (sdk && typeof sdk.define === "function") {
    sdk.define("web.View", [], () => View);
    sdk.define("web.WithSearch", [], () => WithSearch);
    sdk.define("web.Controller", [], () => Controller);
    sdk.define("web.Renderer", [], () => Renderer);
    sdk.define("web.ArchParser", [], () => ArchParser);
    sdk.define("web.viewsRegistry", [], () => viewsRegistry);
  }
  if (window.odoo && typeof window.odoo === "object")
    Object.assign(window.odoo, { View, WithSearch, Controller, Renderer,
      ArchParser, registry: sdk.registry, views: viewsRegistry });

  runtime.View = View;
  runtime.WithSearch = WithSearch;
  runtime.Controller = Controller;
  runtime.ViewComponent = ViewComponent;
  runtime.Renderer = Renderer;
  runtime.ArchParser = ArchParser;
  runtime.VIEW_TYPE_FAMILIES = VIEW_TYPE_FAMILIES;
  runtime.viewTypeFamily = viewTypeFamily;
  runtime.viewsRegistry = viewsRegistry;
  runtime.registerViewDescription = registerViewDescription;
  runtime.resolveViewDescription = resolveViewDescription;
  runtime.normalizeViewDescription = normalizeViewDescription;
  runtime.ViewBuilder = ViewBuilder;
  runtime.writeStore = writeStore;
export { View, WithSearch, Controller, ViewComponent, Renderer, ArchParser, VIEW_TYPE_FAMILIES, viewTypeFamily, viewsRegistry, registerViewDescription, resolveViewDescription, normalizeViewDescription, ViewBuilder, writeStore };
