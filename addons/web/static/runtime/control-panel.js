import { Component } from "./component.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /**
   * Odoo control panel: breadcrumb and create/edit/save/discard buttons on the
   * left, cog and pager on the right, with the composed search view below.
   * Child components live in stable [data-slot] hosts.
   */
  class ControlPanel extends Component {
    static get viewType() { return "control-panel"; }
    static get template() { return "web.ControlPanel"; }

    constructor(props, env) {
      super(props, env);
      this._panelState = this.useState({ selection: 0, selectedIds: [], sync: 0 });
      this.cog = props.cog || new runtime.Cog(props, env);
      this.add(this.cog, "cog");
      if (props.searchView) this.add(props.searchView, "search");
      // Select -> Act: reactive selection state drives Edit and cog templates.
      this.on("selection-change", (payload) => {
        this._panelState.selectedIds = payload && Array.isArray(payload.ids)
          ? payload.ids.map(Number) : [];
        this._panelState.selection += 1;
        this._panelState.sync += 1;
      });
      // JWC-SURF-003: pager, breadcrumbs and view-switcher follow the active action and search model.
      this.on("search:changed", () => this.syncState());
      this.on("ACTION_MANAGER:UPDATE", () => this.syncState());
    }

    /** Recomputes derived panel state; mounted effects handle the render. */
    syncState() {
      this._panelState.sync += 1;
      return this;
    }

    /** JWC-SURF-003 view-switcher entries and active mode from the shared store. */
    viewSwitcherState() {
      void this._panelState.sync;
      const store = this.props.store;
      const get = store && typeof store.get === "function"
        ? (key) => store.get(key) : () => null;
      return { modes: runtime.switchableViewModes(get("views")), active: get("viewType") || "" };
    }

    get mode() { return this.props.mode === "edit" ? "edit" : "read"; }

    /** Single-record form sheets do not display a search view. */
    showSearch() { return !this.props.form; }

    update(patch) {
      const next = Object.assign({}, this.props, patch || {});
      if (patch && patch.model !== undefined) {
        if (this.props.search && typeof this.props.search.setModel === "function")
          this.props.search.setModel(patch.model);
        this.cog.setModel(patch.model);
      }
      this.updateProps(next);
      this.cog.updateProps(next);
      return this;
    }

    selectedIds() {
      if (this._panelState && this._panelState.selection > 0)
        return (this._panelState.selectedIds || []).map(Number);
      return typeof this.props.getSelectedIds === "function"
        ? (this.props.getSelectedIds() || []).map(Number) : [];
    }

    pagerState() {
      void this._panelState.sync;
      const store = this.props.store;
      const search = this.props.search;
      const total = Number(store && store.get ? store.get("total") : 0) || 0;
      if (this.props.form) {
        const index = this.props.formIndex;
        if (index == null || index < 0 || total <= 0) return null;
        return {
          from: index + 1, to: index + 1, total: total,
          firstDisabled: index <= 0,
          nextDisabled: index + 1 >= total,
          lastDisabled: index + 1 >= total
        };
      }
      if (!search || !store) return null;
      const limit = Number(search.limit) || 20;
      const offset = Number(search.offset) || 0;
      const from = total ? offset + 1 : 0;
      const to = offset + Math.min(limit, Math.max(0, total - offset));
      const lastOffset = Math.max(0, Math.floor((total - 1) / limit) * limit);
      return {
        from: from, to: to, total: total,
        firstDisabled: offset <= 0,
        nextDisabled: offset + limit >= total,
        lastDisabled: offset >= lastOffset
      };
    }

    /** Button descriptors consumed by the web.ControlPanel template. */
    panelButtons() {
      if (!this.props.model) return [];
      const flags = this.props.activeActions || {};
      const allowed = (key) => flags[key] !== false;
      if (this.mode === "edit") {
        return [
          { action: "cp-save", label: "Save" },
          { action: "cp-discard", label: "Discard" }
        ];
      }
      const buttons = [];
      if (allowed("create")) buttons.push({ action: "cp-create", label: "Create" });
      if (allowed("edit"))
        buttons.push({ action: "cp-edit", label: "Edit", disabled: this.selectedIds().length !== 1 });
      return buttons;
    }

    /** Clickable Odoo breadcrumb trail: Home / app / opened actions / current. */
    breadcrumbLinks() {
      const state = this.props.state || {};
      const trail = state.breadcrumbs
        || (this.props.store && this.props.store.get("breadcrumbs")) || [];
      const links = [{ label: "Home", index: -1 }];
      const app = state.activeApp || (this.props.store && this.props.store.get("activeApp"));
      if (app) links.push({ label: app.shortDesc || app.name || "App", index: -2 });
      for (let i = 0; i < trail.length; i++)
        links.push({ label: trail[i].title, index: i });
      const parts = String(this.props.title || "").split(" / ").filter(Boolean);
      if (parts.length > 1) {
        if (trail.length) links[links.length - 1] = { label: parts[0], index: trail.length - 1 };
        else links.push({ label: parts[0], index: -2 });
        return { links: links, current: parts.slice(1).join(" / ") };
      }
      const current = links.pop();
      return { links: links, current: (current && current.label) || parts[0] || "" };
    }

    panelTitle() {
      return this.props.title || this.props.actionName || this.props.model || "";
    }

    onAction(action, event, target) {
      if (action === "cp-breadcrumb") {
        if (this.props.onBreadcrumb) this.props.onBreadcrumb(Number(target.dataset.index));
        return;
      }
      if (action === "cp-create") {
        if (this.props.onNew) this.props.onNew();
        return;
      }
      if (action === "cp-edit") {
        const ids = this.selectedIds();
        if (ids.length === 1 && this.props.onEdit) this.props.onEdit(ids[0]);
        else if (this.props.notify) this.props.notify("Select one record to edit", "warn");
        return;
      }
      if (action === "cp-save") {
        if (this.props.onSave) this.props.onSave();
        return;
      }
      if (action === "cp-discard") {
        if (this.props.onDiscard) this.props.onDiscard();
        return;
      }
      if (action === "cp-switch-view" && target && target.dataset && target.dataset.view) {
        if (this.props.onSwitchView) this.props.onSwitchView(target.dataset.view);
        return;
      }
      if (this.props.form) {
        if (typeof this.props.onFormNavigate !== "function") return;
        const index = this.props.formIndex;
        const total = Number(this.props.store && this.props.store.get
          ? this.props.store.get("total") : 0) || 0;
        if (index == null || index < 0) return;
        if (action === "cp-page-first") this.props.onFormNavigate(0);
        else if (action === "cp-page-prev") this.props.onFormNavigate(index - 1);
        else if (action === "cp-page-next") this.props.onFormNavigate(index + 1);
        else if (action === "cp-page-last") this.props.onFormNavigate(total - 1);
        return;
      }
      const search = this.props.search;
      if (!search) return;
      if (action === "cp-page-first") search.setOffset(0);
      else if (action === "cp-page-prev") search.setOffset(Math.max(0, search.offset - search.limit));
      else if (action === "cp-page-next") search.setOffset(search.offset + search.limit);
      else if (action === "cp-page-last") {
        const total = Number(this.props.store && this.props.store.get
          ? this.props.store.get("total") : 0) || 0;
        const limit = Number(search.limit) || 20;
        search.setOffset(Math.max(0, Math.floor((total - 1) / limit) * limit));
      } else return;
      if (typeof this.props.renderActiveView === "function") this.props.renderActiveView();
    }

    reset() {
      return this.update({ title: "", actionName: "", model: "", mode: "read", total: 0 });
    }
  }

  runtime.ControlPanel = ControlPanel;
export { ControlPanel };
