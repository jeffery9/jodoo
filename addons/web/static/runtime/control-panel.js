(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /**
   * Odoo control panel: breadcrumb, action buttons (cog), pager and the
   * composed search view. Child components live in stable [data-slot] hosts.
   */
  class ControlPanel extends runtime.Component {
    static get viewType() { return "control-panel"; }

    constructor(props, env) {
      super(props, env);
      this.cog = props.cog || new runtime.Cog(props, env);
      this.add(this.cog, "cog");
      if (props.searchView) this.add(props.searchView, "search");
    }

    update(patch) {
      Object.assign(this.props, patch || {});
      this.cog.props = this.props;
      return this.render();
    }

    pagerHtml() {
      const store = this.props.store;
      const search = this.props.search;
      if (!search || !store) return "";
      const total = Number(store.get ? store.get("total") : 0) || 0;
      const limit = Number(search.limit) || 20;
      const offset = Number(search.offset) || 0;
      const from = total ? offset + 1 : 0;
      const to = offset + Math.min(limit, Math.max(0, total - offset));
      return '<span class="o_pager_value">' + from + "-" + to + " / " + total + "</span>"
        + '<button type="button" class="o_pager_button" data-action="cp-page-prev"'
        + (offset <= 0 ? " disabled" : "") + ' aria-label="Previous page">\u2039</button>'
        + '<button type="button" class="o_pager_button" data-action="cp-page-next"'
        + (offset + limit >= total ? " disabled" : "") + ' aria-label="Next page">\u203a</button>';
    }

    html() {
      const title = this.props.title || this.props.actionName || this.props.model || "";
      const pager = this.pagerHtml();
      return '<div class="o_control_panel_main">'
        + '<div class="o_control_panel_breadcrumb" data-region="breadcrumb">'
        + '<span class="o_breadcrumb_current">' + escapeHtml(title) + "</span></div>"
        + '<div class="o_control_panel_actions" data-slot="cog"></div>'
        + (pager ? '<div class="o_control_panel_pager" data-region="pager">' + pager + "</div>" : "")
        + '</div><div class="o_control_panel_secondary" data-slot="search"></div>';
    }

    onAction(action, event, target) {
      const search = this.props.search;
      if (!search) return;
      if (action === "cp-page-prev") search.setOffset(Math.max(0, search.offset - search.limit));
      else if (action === "cp-page-next") search.setOffset(search.offset + search.limit);
      else return;
      if (typeof this.props.renderActiveView === "function") this.props.renderActiveView();
    }

    reset() {
      return this.update({ title: "", actionName: "", model: "", total: 0 });
    }
  }

  runtime.ControlPanel = ControlPanel;
})();
