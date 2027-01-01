(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  /**
   * Project-specific Gantt renderer over the generic runtime.GanttView.
   * The timeline, controls and data projection are owned by the view stack;
   * this class only composes PMP decorations (critical path, date constraints,
   * resource markers and a QWeb summary partial).
   */
  class ProjectGanttView extends runtime.GanttView {
    static get viewType() { return "gantt"; }
    static get template() { return "web.GanttView"; }

    ganttTitle() { return "Project Gantt"; }

    rowClass(task) {
      return super.rowClass(task)
        + (task && task.schedule_state === "constraint_violation" ? " o_project_gantt_violation" : "");
    }

    barClass(task) {
      return super.barClass(task)
        + (task && task.is_critical ? " o_project_gantt_critical" : "");
    }

    taskMarkers(task) {
      const data = this.ganttData();
      const constraints = Array.isArray(data.constraints) ? data.constraints : [];
      const badges = [];
      if (task && task.is_critical) badges.push("Critical");
      if (task && task.float_total_days > 0) badges.push("Float " + task.float_total_days + "d");
      for (const c of constraints) {
        if (c.task_id === task.id && c.date_constraint && c.date_constraint !== "none")
          badges.push(c.date_constraint);
      }
      if (!badges.length) return super.taskMarkers(task);
      return runtime.markSafe('<span class="o_project_gantt_badges">'
        + badges.map((b) => '<span class="o_project_gantt_badge">' + escapeHtml(b) + "</span>").join("")
        + "</span>");
    }

    /** Composes the project summary QWeb partial instead of building HTML strings. */
    ganttFooterMarkup() {
      const data = this.ganttData();
      const rendered = runtime.renderTemplate("project.GanttSummary", {
        critical: Array.isArray(data.critical_path) ? data.critical_path.length : 0,
        constraints: Array.isArray(data.constraints) ? data.constraints.length : 0,
        dependencies: Array.isArray(data.dependencies) ? data.dependencies.length : 0,
        finish: data.project_finish || ""
      });
      return runtime.markSafe(rendered == null ? "" : rendered);
    }
  }

  const gantt = runtime.resolveViewDescription("gantt");
  sdk.registry.category("views").add("project_gantt", {
    type: "gantt",
    Controller: ProjectGanttView,
    props: gantt ? gantt.props : undefined
  }, { force: true });
})();
