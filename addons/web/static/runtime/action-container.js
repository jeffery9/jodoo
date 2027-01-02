import * as sdk from "../sdk/index.js";
import { Component } from "./component.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** Odoo ActionContainer: owns the active action, control panel and view lifecycle. */
  class ActionContainer extends Component {
    static get viewType() { return "action-container"; }
    static get template() { return "web.ActionContainer"; }

    constructor(props, env) {
      super(props, env);
      this.controlPanel = props.controlPanel || null;
      if (this.controlPanel) this.add(this.controlPanel, "controlPanel");
      this.hosts = {};
      this.action = null;
      this.inlineForm = false;
      this.formResId = null;
      this.formIndex = null;
      this.token = 0;
      // JWC-SURF-001: subscribe to canonical action-manager update notifications.
      this.on("ACTION_MANAGER:UPDATE", (payload) => {
        if (payload && Object.prototype.hasOwnProperty.call(payload, "action")) {
          this.setAction(payload.action, payload.title);
          this.render();
        }
      });
    }

    /** §10.4.5 main-stack recorders: leave guard and shared global state. */
    _viewStateRecorder() {
      const props = this.props || {};
      return [
        ["__beforeLeave__", (action, options) => {
          if (options && options.forceLeave) return true;
          for (const builder of [props.formBuilder, props.viewBuilder]) {
            const built = builder && typeof builder.current === "function" ? builder.current() : null;
            if (built && built.record && built.record.isDirty) return false;
          }
          return true;
        }],
        ["__getGlobalState__", () => {
          const manager = this._viewStateManager();
          if (!manager || !props.search) return {};
          const search = props.search;
          return {
            searchModel: manager.exportSearchModelState(search, {
              context: manager.deriveContext(search.context),
              orderBy: manager.getOrderBy()
            }),
            searchPanel: manager.exportSearchPanelState(props.searchPanelProfile || {})
          };
        }],
        ["__getLocalState__", () => {
          const manager = this._viewStateManager();
          const exported = manager && manager.exportedState;
          return exported && typeof exported === "object" ? Object.assign({}, exported) : {};
        }]
      ];
    }

    /** Exports outgoing local/global state before a non-dialog transition. */
    exportState(action) {
      const manager = this._viewStateManager();
      if (!manager) return null;
      const target = action || this.action || (this.props.store && this.props.store.get("action"));
      return manager.exportState(target, { root: this.current() });
    }

    /** Imports exported local state and action global state into the incoming controller. */
    importState(state, globalState) {
      const manager = this._viewStateManager();
      if (!manager) return null;
      manager.importState(state, globalState);
      const global = manager.globalState || {};
      if (global.searchPanel && typeof manager.importSearchPanelState === "function")
        manager.importSearchPanelState(this.props.searchPanelProfile || {}, global.searchPanel);
      return manager.exportedState;
    }

    /** Resolves the live [data-slot] hosts after each template patch. */
    syncChildren() {
      if (this.el && typeof this.el.querySelectorAll === "function") {
        const slots = Object.create(null);
        for (const el of this.el.querySelectorAll("[data-slot]"))
          slots[el.getAttribute("data-slot")] = el;
        this.hosts = slots;
      }
      return super.syncChildren();
    }

    mount(container) {
      if (this.mounted) return this;
      if (!container || typeof container.querySelectorAll !== "function")
        throw new Error("mount container is required");
      this.mountInto(container);
      const viewStore = this.props.viewStore;
      if (viewStore && typeof viewStore.subscribe === "function") {
        this._storeUnsub = viewStore.subscribe((patch) => {
          if (patch && patch.total !== undefined && this.controlPanel)
            this.controlPanel.update({ total: patch.total });
        });
      }
      if (this.hosts.content) {
        this._selectionListener = () => this.refreshCog();
        this.hosts.content.addEventListener("change", this._selectionListener);
      }
      return this;
    }

    unmount() {
      if (!this.mounted) return this;
      this.close();
      if (this._storeUnsub) this._storeUnsub();
      this._storeUnsub = null;
      if (this._selectionListener && this.hosts.content)
        this.hosts.content.removeEventListener("change", this._selectionListener);
      this._selectionListener = null;
      // The shell root is owned by index.html, not by this component.
      this.el = null;
      super.unmount();
      this.mounted = false;
      return this;
    }

    refreshCog() {
      if (this.controlPanel) {
        if (this.controlPanel.cog) this.controlPanel.cog.render();
        this.controlPanel.render();
      }
      return this;
    }

    setAction(action, title) {
      this.action = action || null;
      const store = this.props.store;
      if (store) {
        store.set("action", this.action);
        if (title) store.set("actionName", title);
      }
      if (this.controlPanel)
        this.controlPanel.update({
          action: this.action,
          title: title || (this.action && this.action.name) || (store && store.get("model")) || ""
        });
      return this;
    }

    /** Loads view descriptors for a model action and mounts its initial view. */
    openView(model, modes, domain, options) {
      const opt = options || {};
      const props = this.props;
      const store = props.store;
      const gate = props.gate;
      const viewBuilder = props.viewBuilder;
      const dataset = props.dataset;
      const search = props.search;
      if (!store || !viewBuilder || !dataset || !search) return Promise.resolve(null);
      if (typeof search.setModel === "function") search.setModel(model);
      if (!opt.dialog) this.exportState();
      if (this.inlineForm) this.closeForm(false);
      this.token = gate && typeof gate.next === "function" ? gate.next("view") : ++this.token;
      const token = this.token;
      if (props.viewStore)
        props.viewStore.patch({ records: [], total: 0, expandedGroups: new Set(), calendarMonth: null });
      if (this.hosts.content)
        runtime.patchElement(this.hosts.content, props.sdk.Shell.Skeleton.html(4));
      const requested = String(modes || "list,form,search").split(",")
        .map((m) => m.trim()).filter(Boolean);
      const viewOptions = Object.create(null);
      for (const key of ["toolbar", "load_filters", "mobile", "debug", "action_id",
        "embedded_action_id", "embedded_parent_res_id", "view_id"])
        if (opt[key] !== undefined && opt[key] !== null) viewOptions[key] = opt[key];
      if (opt.embeddedActionId != null && viewOptions.embedded_action_id === undefined)
        viewOptions.embedded_action_id = opt.embeddedActionId;
      if (opt.embeddedParentResId != null && viewOptions.embedded_parent_res_id === undefined)
        viewOptions.embedded_parent_res_id = opt.embeddedParentResId;
      return dataset.loadViews(model, requested, viewOptions).then((data) => {
        if (gate && typeof gate.isCurrent === "function" && !gate.isCurrent("view", token))
          return null;
        const description = runtime.normalizeViewDescription(data);
        const stateViews = Object.create(null);
        for (const [mode, desc] of Object.entries(description.views || {}))
          if (desc && typeof desc.arch === "string" && desc.arch.trim()) stateViews[mode] = desc;
        store.set("views", stateViews);
        store.set("fields", description.fields || {});
        const ir = Object.create(null);
        for (const mode of Object.keys(stateViews)) {
          const descriptor = stateViews[mode];
          const compiled = props.sdk.ArchCompiler.compile(descriptor.arch, descriptor.ir);
          if (compiled) ir[mode] = compiled;
        }
        store.set("ir", ir);
        search.setSearchIR(ir.search || null);
        const irFilters = description.views && description.views.search
          && description.views.search.irFilters;
        if (Array.isArray(irFilters) && typeof search.loadIrFilters === "function")
          search.loadIrFilters(irFilters);
        if (typeof props.enrichSearchSpec === "function")
          props.enrichSearchSpec(description.fields || {});
        if (opt.hash) {
          if (typeof props.restoreSharedSearch === "function")
            props.restoreSharedSearch(opt.hash);
          else search.restore(opt.hash);
        } else {
          search.reset();
          const manager = this._viewStateManager();
          const shared = manager && manager.globalState && manager.globalState.searchModel;
          if (shared && typeof manager.importSearchModelState === "function")
            manager.importSearchModelState(search, shared);
        }
        const manager = this._viewStateManager();
        if (manager) this.importState(manager.exportedState,
          (this.action && this.action.globalState) || manager.globalState);
        const keys = runtime.switchableViewModes(stateViews);
        const firstRequested = requested.find((mode) => keys.includes(mode));
        const mobilePreferred = opt.mobileViewMode && keys.includes(opt.mobileViewMode)
          ? opt.mobileViewMode : null;
        const viewType = sdk.selectInitialView(
          { view_mode: requested.join(","), views: requested.map((m) => [false, m]) },
          { hash: opt.hash, resId: opt.resId, mobileViewMode: mobilePreferred,
            viewport: opt.viewport != null ? opt.viewport
              : (opt.mobileViewMode ? "SM" : "XL"),
            availableViews: keys }) || (opt.hash && opt.hash.view && keys.includes(opt.hash.view)
              ? opt.hash.view : (opt.resId ? "form" : (mobilePreferred || firstRequested || keys[0])));
        store.set("model", model);
        store.set("domain", domain || []);
        store.set("viewType", viewType);
        if (props.setBreadcrumb) props.setBreadcrumb(store.get("actionName") || model);
        if (props.chrome) props.chrome.refresh();
        if (this.controlPanel) this.controlPanel.update({
          title: store.get("actionName") || model,
          model: model,
          mode: "read",
          form: viewType === "form",
          activeActions: sdk.ArchCompiler.activeActions(
            (store.get("ir") || {})[viewType]),
          total: store.get("total")
        });
        if (opt.resId && props.openForm) props.openForm(model, opt.resId);
        else return this.renderActiveView();
        return null;
      }).catch((e) => {
        if (props.fail) props.fail(e);
        return null;
      });
    }

    switchView(viewType) {
      const store = this.props.store;
      const views = (store && store.get("views")) || {};
      if (!runtime.isSwitchableView(viewType) || !views[viewType]) {
        if (this.props.notify) {
          this.props.notify(runtime.isSwitchableView(viewType)
            ? "unknown view type: " + viewType
            : String(viewType) + " view is not switchable", "warn");
        }
        return null;
      }
      if (this.inlineForm) this.closeForm(false);
      if (store) store.set("viewType", viewType);
      if (this.props.chrome) this.props.chrome.refresh();
      return this.renderActiveView();
    }

    /** Odoo inline form sheet: existing records open readonly, new records open editable. */
    openForm(model, id, index) {
      const props = this.props;
      const content = this.hosts.content;
      if (!content || !props.formBuilder) return null;
      if (this.inlineForm) this.closeForm(false);
      const store = props.store;
      const ctx = typeof props.viewContext === "function" ? props.viewContext() : {};
      const readonly = id != null && id !== "" && !ctx.forceEdit;
      ctx.model = model || (store && store.get("model"));
      ctx.resId = id || null;
      ctx.inline = true;
      ctx.dialog = false;
      ctx.readonly = readonly;
      ctx.onFormClose = () => this.closeForm(false);
      ctx.onFormTitle = (title) => {
        if (!this.inlineForm || !this.controlPanel || !title) return;
        const action = store && store.get("actionName");
        this.controlPanel.update({ title: action ? action + " / " + title : title });
      };
      content.classList.add("o_form_sheet_container");
      const listView = props.viewBuilder ? props.viewBuilder.current() : null;
      if (listView && listView.props && listView.props.state
          && listView.props.state.expandedGroups instanceof Set)
        this._expandedGroups = new Set(listView.props.state.expandedGroups);
      if (props.viewBuilder) props.viewBuilder.destroy();
      this.inlineForm = true;
      this.formResId = id == null || id === "" ? null : Number(id);
      this.formIndex = index == null ? this.indexOfRecord(model, this.formResId) : index;
      if (store) {
        store.set("formMode", readonly ? "read" : "edit");
        store.set("formResId", this.formResId);
      }
      if (this.controlPanel) this.controlPanel.update({
        mode: readonly ? "read" : "edit",
        form: true,
        formEditable: false,
        formIndex: this.formIndex,
        title: (store && store.get("actionName")) || ctx.model || ""
      });
      return props.formBuilder.mount("form", ctx, content);
    }

    /** Position of a opened record inside the current search result set, or null. */
    indexOfRecord(model, id) {
      if (id == null || !Number.isSafeInteger(Number(id))) return null;
      const props = this.props;
      const records = (props.viewStore && props.viewStore.get("records")) || [];
      const pos = records.findIndex((r) => Number(r.id) === Number(id));
      if (pos < 0) return null;
      return (Number(props.search && props.search.offset) || 0) + pos;
    }

    /** Navigates to an absolute index within the current search results. */
    navigateForm(index) {
      if (!this.inlineForm || this.formIndex == null) return null;
      const props = this.props;
      const store = props.store;
      const search = props.search;
      const total = Number(store && store.get("total") || 0) || 0;
      if (total <= 0) return null;
      const target = Math.max(0, Math.min(total - 1, Number(index) || 0));
      if (target === this.formIndex) return null;
      const model = store.get("model");
      return props.dataset.searchRead(model, search ? search.domain : [], ["id"],
        search ? search.order : "", 1, target).then((data) => {
        const row = data && data.records && data.records[0];
        if (!row || row.id == null) return null;
        if (store) store.set("total", Number(data.total) || total);
        return this.openForm(model, row.id, target);
      });
    }

    /** Reloads the open inline form after an object button mutates the record. */
    refreshInlineForm() {
      if (!this.inlineForm || this.formResId == null) return null;
      const store = this.props.store;
      const model = store && store.get("model");
      return this.openForm(model, this.formResId, this.formIndex);
    }

    /** Switches an open inline form from Odoo readonly mode into edit mode. */
    editForm() {
      if (!this.inlineForm) return null;
      const store = this.props.store;
      if (store) store.set("formMode", "edit");
      if (this.controlPanel) this.controlPanel.update({ mode: "edit" });
      const form = this.props.formBuilder ? this.props.formBuilder.current() : null;
      if (form && typeof form.setReadonly === "function") form.setReadonly(false);
      return form;
    }

    /** Leaves inline form mode without touching the modal dialog used by target=new actions. */
    closeForm(rerender) {
      if (!this.inlineForm) return null;
      this.inlineForm = false;
      this.formResId = null;
      this.formIndex = null;
      if (this.props.formBuilder) this.props.formBuilder.destroy();
      if (this.hosts.content) this.hosts.content.classList.remove("o_form_sheet_container");
      const store = this.props.store;
      if (store) {
        store.set("formMode", "read");
        store.set("formResId", null);
      }
      if (this.controlPanel) this.controlPanel.update({
        mode: "read",
        form: false,
        formEditable: false,
        title: (store && (store.get("actionName") || store.get("model"))) || ""
      });
      return rerender === false ? null : this.renderActiveView();
    }

    renderActiveView(renderSearch) {
      const props = this.props;
      const store = props.store;
      if (!store || !store.get("model")) return null;
      if (this.inlineForm) {
        if (this.controlPanel) this.controlPanel.update({
          total: store.get("total"), form: true, formEditable: false, formIndex: this.formIndex
        });
        if (renderSearch !== false && props.searchView) props.searchView.render();
        this.refreshCog();
        return props.formBuilder ? props.formBuilder.current() : null;
      }
      if (typeof props.syncSearchState === "function") props.syncSearchState();
      if (typeof props.encodeHash === "function") props.encodeHash();
      const viewType = store.get("viewType");
      const surface = props.resolveViewSurface(viewType);
      const content = this.hosts.content;
      if (!surface) {
        if (props.fallback) props.fallback(props.viewSurfaceId(viewType), "unimplemented-view-type");
        if (renderSearch !== false && props.searchView) props.searchView.render();
        this.refreshCog();
        return null;
      }
      if (content) {
        runtime.patchElement(content, "");
        const restored = props.viewBuilder.mount(surface.viewType, props.viewContext(), content);
        if (this._expandedGroups && restored && restored.props && restored.props.state
            && restored.props.state.expandedGroups instanceof Set) {
          for (const key of this._expandedGroups) restored.props.state.expandedGroups.add(key);
          if (this._expandedGroups.size && typeof restored.loadGroupItems === "function")
            restored.loadGroupItems();
        }
        content.dataset.shellActive = "native";
        const manager = this._viewStateManager();
        const scroll = manager && manager.exportedState
          && (manager.exportedState.rendererScrollPositions || manager.exportedState.scroll);
        if (manager && scroll && typeof manager.restoreScroll === "function")
          manager.restoreScroll(this.el, content,
            Boolean(props.store && props.store.get("isSmall")), scroll);
      }
      if (this.controlPanel) this.controlPanel.update({
        total: store.get("total"), form: viewType === "form",
        formEditable: viewType === "form" && !this.inlineForm,
        activeActions: sdk.ArchCompiler.activeActions((store.get("ir") || {})[viewType])
      });
      if (renderSearch !== false && props.searchView) props.searchView.render();
      this.refreshCog();
      return props.viewBuilder.current();
    }

    selectedIds() {
      const content = this.hosts.content;
      if (!content) return [];
      return Array.from(content.querySelectorAll("input[data-id]"))
        .filter((el) => !!el.checked)
        .map((el) => Number(el.dataset.id)).filter((id) => Number.isSafeInteger(id));
    }

    close() {
      if (this.inlineForm) this.closeForm(false);
      if (this.props.viewStore)
        this.props.viewStore.patch({ records: [], total: 0, expandedGroups: new Set(), calendarMonth: null });
      if (this.props.viewBuilder) this.props.viewBuilder.destroy();
      if (this.hosts.content) {
        runtime.patchElement(this.hosts.content, "");
        delete this.hosts.content.dataset.shellActive;
      }
      if (this.controlPanel) {
        this.controlPanel.update({ title: "", actionName: "", model: "", mode: "read",
          form: false, formIndex: null, total: 0 });
        this.refreshCog();
      }
      this.action = null;
      return this;
    }

    current() {
      return this.props.viewBuilder ? this.props.viewBuilder.current() : null;
    }
  }

  runtime.ActionContainer = ActionContainer;
export { ActionContainer };
