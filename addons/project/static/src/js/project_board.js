(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  /**
   * Odoo-style js_class kanban renderer for project.task in the project
   * management application.
   *
   * The page, its columns, labels and buttons are owned by the webclient view
   * stack: the ir.ui.view arch selects this renderer and the server's fields_get
   * selection metadata supplies every column and label. This class only
   * decorates the card the generic KanbanView already renders.
   */
  class ProjectKanbanView extends runtime.KanbanView {
    static get viewType() { return "kanban"; }

    cardDecoration(record) {
      const badges = [];
      for (const name of ["priority", "due_date", "project_id", "service_id"]) {
        const meta = this.fields[name];
        const value = record[name];
        if (!meta || value == null || value === "") continue;
        badges.push('<span class="o_project_badge o_project_' + escapeHtml(name) + '">'
          + escapeHtml(this.formatValue(name, value)) + "</span>");
      }
      return badges.length ? '<div class="o_project_badges">' + badges.join("") + "</div>" : "";
    }
  }

  const kanban = runtime.resolveViewDescription("kanban");
  sdk.registry.category("views").add("project_board", {
    type: "kanban",
    Controller: ProjectKanbanView,
    props: kanban ? kanban.props : undefined
  }, { force: true });
})();