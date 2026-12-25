(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /**
   * Odoo control panel: breadcrumb and create/edit/save/discard buttons on the
   * left, cog and pager on the right, with the composed search view below.
   * Child components live in stable [data-slot] hosts.
   */
  class ControlPanel extends runtime.Component {
    static get viewType() { return "control-panel"; }

    constructor(props, env) {
      super(props, env);
      this.cog = props.cog || new runtime.Cog(props, env);
      this.add(this.cog, "cog");
      if (props.searchView) this.add(props.searchView, "search");
      // Select -> Act: refresh Edit and cog visibility as soon as the selection changes.
      this.on("selection-change", () => {
        this.render();
        this.cog.render();
      });
    }

    get mode() { return this.props.mode === "edit" ? "edit" : "read"; }

    update(patch) {
      Object.assign(this.props, patch || {});
      this.cog.props = this.props;
      if (patch && patch.model !== undefined) {
        if (this.props.search && typeof this.props.search.setModel === "function")
          this.props.search.setModel(patch.model);
        this.cog.setModel(patch.model);
      }
      this.cog.render();
      return this.render();
    }

    selectedIds() {
      return typeof this.props.getSelectedIds === "function"
        ? (this.props.getSelectedIds() || []).map(Number) : [];
    }

    pagerHtml() {
      const store = this.props.store;
      const search = this.props.search;
      if (!search || !store || this.props.form) return "";
      const total = Number(store.get ? store.get("total") : 0) || 0;
      const limit = Number(search.limit) || 20;
      const offset = Number(search.offset) || 0;
      const from = total ? offset + 1 : 0;
      const to = offset + Math.min(limit, Math.max(0, total - offset));
      const lastOffset = Math.max(0, Math.floor((total - 1) / limit) * limit);
      return '<button type="button" class="o_pager_button o_pager_first" data-action="cp-page-first"'
        + (offset <= 0 ? " disabled" : "") + ' aria-label="First page">\u00ab</button>'
        + '<button type="button" class="o_pager_button" data-action="cp-page-prev"'
        + (offset <= 0 ? " disabled" : "") + ' aria-label="Previous page">\u2039</button>'
        + '<span class="o_pager_value">' + from + "-" + to + " / " + total + "</span>"
        + '<button type="button" class="o_pager_button" data-action="cp-page-next"'
        + (offset + limit >= total ? " disabled" : "") + ' aria-label="Next page">\u203a</button>'
        + '<button type="button" class="o_pager_button o_pager_last" data-action="cp-page-last"'
        + (offset >= lastOffset ? " disabled" : "") + ' aria-label="Last page">\u00bb</button>';
    }

    /** Odoo read mode shows Create/Edit; edit mode shows Save/Discard. */
    buttonsHtml() {
      if (!this.props.model) return "";
      const cls = ' class="o_control_panel_button"';
      if (this.mode === "edit") {
        return '<button type="button"' + cls + ' data-action="cp-save">Save</button>'
          + '<button type="button"' + cls + ' data-action="cp-discard">Discard</button>';
      }
      const selected = this.selectedIds();
      return '<button type="button"' + cls
        + ' data-action="cp-create">Create</button>'
        + '<button type="button"' + cls + ' data-action="cp-edit"'
        + (selected.length !== 1 ? " disabled" : "") + ">Edit</button>";
    }

    breadcrumbHtml(title) {
      const parts = String(title || "").split(" / ").filter(Boolean);
      if (parts.length < 2)
        return '<span class="o_breadcrumb_current">' + escapeHtml(title) + "</span>";
      return parts.slice(0, -1).map((part, i) =>
        '<button type="button" class="o_breadcrumb_link" data-action="cp-breadcrumb"'
        + ' data-index="' + i + '">' + escapeHtml(part) + "</button>"
        + '<span class="o_breadcrumb_separator" aria-hidden="true">/</span>').join("")
        + '<span class="o_breadcrumb_current">' + escapeHtml(parts[parts.length - 1])
        + "</span>";
    }

    html() {
      const title = this.props.title || this.props.actionName || this.props.model || "";
      const pager = this.pagerHtml();
      return '<div class="o_control_panel_main">'
        + '<div class="o_control_panel_left">'
        + '<div class="o_control_panel_breadcrumb" data-region="breadcrumb">'
        + this.breadcrumbHtml(title) + "</div>"
        + '<div class="o_control_panel_buttons" data-region="buttons">'
        + this.buttonsHtml() + "</div></div>"
        + '<div class="o_control_panel_right">'
        + '<div class="o_control_panel_pager" data-region="pager">' + pager + "</div>"
        + '<div class="o_control_panel_actions" data-slot="cog"></div></div>'
        + '</div><div class="o_control_panel_secondary" data-slot="search"></div>';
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
})();
