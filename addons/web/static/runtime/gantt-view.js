import { ViewComponent } from "./view.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

/** Bounded timeline so a hostile gantt_data payload cannot freeze the browser. */
const MAX_BUCKETS = 60;
const MS_PER_DAY = 86400000;

function epochDay(iso) {
  if (typeof iso !== "string" || !/^\d{4}-\d{2}-\d{2}$/.test(iso)) return null;
  const ms = Date.parse(iso + "T00:00:00Z");
  return Number.isFinite(ms) ? Math.floor(ms / MS_PER_DAY) : null;
}

function isoDay(epoch) {
  return new Date(epoch * MS_PER_DAY).toISOString().slice(0, 10);
}

/** Generic Odoo-style Gantt view: server-computed plan, class-only timeline cells. */
class GanttView extends ViewComponent {
  static get viewType() { return "gantt"; }
  static get template() { return "web.GanttView"; }

  constructor(props, env) {
    super(props, env);
    this._ganttState = this.useState({ revision: 0, scale: "week" });
    this._ganttData = { scale: "week", tasks: [], dependencies: [],
      constraints: [], resource_load: [], diagnostics: [], critical_path: [] };
  }

  onMounted() { this.load(); }

  scale() {
    const arch = (this.ir && this.ir.arch) || "";
    const match = /default_scale="([^"]+)"/.exec(arch);
    const declared = match ? match[1] : "week";
    const scale = this._ganttState.scale || declared;
    return scale === "day" || scale === "month" || scale === "week" ? scale : "week";
  }

  load() {
    const token = this.renderToken;
    const scale = this.scale();
    return this.dataset.callKw(this.model, "gantt_data", [this.activeDomain()], { scale })
      .then((data) => {
        if (!this.isCurrentToken(token)) return null;
        this._ganttData = data && typeof data === "object" ? data : {};
        this._ganttState.revision += 1;
        return this._ganttData;
      })
      .catch((e) => this.notify(e && e.message ? e.message : String(e), "error"));
  }

  ganttData() {
    void this._ganttState.revision;
    return this._ganttData || {};
  }

  tasks() {
    const data = this.ganttData();
    return Array.isArray(data.tasks) ? data.tasks : [];
  }

  diagnostics() {
    const data = this.ganttData();
    return Array.isArray(data.diagnostics) ? data.diagnostics : [];
  }

  resourceLoad() {
    const data = this.ganttData();
    return Array.isArray(data.resource_load) ? data.resource_load : [];
  }

  /** Converts the server's working-day horizon into bounded display buckets. */
  columns() {
    const data = this.ganttData();
    const scale = this.scale();
    const start = epochDay(data.date_start);
    if (start === null) return [];
    let end = epochDay(data.date_end);
    if (end === null || end < start) end = start;
    const buckets = [];
    let cursor = start;
    while (cursor <= end && buckets.length < MAX_BUCKETS) {
      let stop = cursor;
      if (scale === "day") stop = cursor;
      else if (scale === "month") {
        const d = new Date(cursor * MS_PER_DAY);
        const next = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 1));
        stop = Math.min(end, Math.floor(next.getTime() / MS_PER_DAY) - 1);
      } else {
        const d = new Date(cursor * MS_PER_DAY);
        const weekday = (d.getUTCDay() + 6) % 7;
        stop = Math.min(end, cursor + (6 - weekday));
      }
      const label = scale === "month"
        ? isoDay(cursor).slice(0, 7)
        : isoDay(cursor);
      buckets.push({ key: isoDay(cursor), label: label, from: isoDay(cursor), to: isoDay(stop) });
      cursor = stop + 1;
    }
    return buckets;
  }

  /** Bucket positions covered by a task, derived only from server dates. */
  barSpan(task) {
    const cols = this.columns();
    const start = epochDay(task && task.date_start);
    if (start === null || !cols.length) return null;
    let end = epochDay(task && task.date_end);
    if (end === null || end < start) end = start;
    let first = -1;
    let last = -1;
    for (let i = 0; i < cols.length; i++) {
      const from = epochDay(cols[i].from);
      const to = epochDay(cols[i].to);
      if (from !== null && to !== null && from <= end && to >= start) {
        if (first < 0) first = i;
        last = i;
      }
    }
    return first < 0 ? null : { first: first, last: last };
  }

  rowClass(task) {
    return "o_gantt_row" + (task && task.is_critical ? " o_gantt_critical_row" : "");
  }

  barClass(task) {
    return "o_gantt_bar" + (task && task.is_critical ? " o_gantt_critical" : "")
      + (task && task.schedule_state === "resource_conflict" ? " o_gantt_conflict" : "");
  }

  taskMarkers(task) {
    if (!task) return "";
    const parts = [];
    if (task.milestone) parts.push('<span class="o_gantt_milestone">M</span>');
    if (task.is_critical) parts.push('<span class="o_gantt_marker_critical">C</span>');
    if (task.schedule_state === "resource_conflict")
      parts.push('<span class="o_gantt_marker_conflict">!</span>');
    return runtime.markSafe(parts.join(""));
  }

  cellClass(task, col) {
    const span = this.barSpan(task);
    if (!span || col.index < span.first || col.index > span.last) return "o_gantt_cell";
    const cls = ["o_gantt_cell", "o_gantt_in_bar"];
    if (col.index === span.first) cls.push("o_gantt_bar_start");
    if (col.index === span.last) cls.push("o_gantt_bar_end");
    if (task.is_critical) cls.push("o_gantt_critical");
    if (task.schedule_state === "resource_conflict") cls.push("o_gantt_conflict");
    return cls.join(" ");
  }

  /** Optional addon composition hook rendered below the timeline and diagnostics. */
  ganttFooterMarkup() { return runtime.markSafe(""); }

  ganttTitle() {
    return "Gantt";
  }

  taskLabel(task) {
    return (task && (task.name || "#" + task.id)) || "";
  }

  taskDates(task) {
    if (!task) return "";
    return (task.date_start || "") + " - " + (task.date_end || "")
      + " (" + (task.duration_days == null ? 0 : task.duration_days) + "d)";
  }

  isBarStart(task, col) {
    const span = this.barSpan(task);
    return !!span && col.index === span.first;
  }

  /** Template helper: pairs each bucket with its index for t-foreach. */
  indexedColumns() {
    return this.columns().map((c, index) => Object.assign({}, c, { index: index }));
  }

  onAction(action, event, target) {
    if (action === "scale") {
      const scale = target && target.dataset.scale;
      if (scale === "day" || scale === "week" || scale === "month") {
        this._ganttState.scale = scale;
        this.load();
      }
      return;
    }
    if (action === "validate" || action === "schedule") {
      const method = action === "validate" ? "validate_schedule" : "action_schedule";
      this.dataset.callKw(this.model, method, [this.activeDomain()], {})
        .then((result) => {
          if (result && Array.isArray(result.diagnostics) && result.diagnostics.length)
            this.notify(result.diagnostics[0].message || result.diagnostics[0].code, "warn");
          else this.notify(method + " executed", "ok");
          this.load();
        })
        .catch((e) => this.notify(e && e.message ? e.message : String(e), "error"));
      return;
    }
    if (action === "level" || action === "smooth") {
      const projectId = this.projectId();
      if (!projectId) { this.notify("A project is required for resource balancing", "warn"); return; }
      const method = action === "level" ? "action_level_resources" : "action_smooth_resources";
      this.dataset.callKw("project.project", method, [[projectId]], {})
        .then(() => this.load())
        .catch((e) => this.notify(e && e.message ? e.message : String(e), "error"));
      return;
    }
    if (action === "open" && target && target.dataset.id)
      this.props.openForm(this.model, Number(target.dataset.id));
  }

  projectId() {
    const records = this.store && this.store.records ? this.store.records : [];
    const context = (this.props && this.props.context) || {};
    if (context.default_project_id) return Number(context.default_project_id);
    for (const row of records) if (row.project_id) return Number(row.project_id);
    const tasks = this.tasks();
    for (const task of tasks) if (task.project_id) return Number(task.project_id);
    return 0;
  }
}

runtime.GanttView = GanttView;
runtime.viewRegistry.add("gantt", GanttView, { sequence: 90 });
runtime.registerViewDescription("gantt", { type: "gantt", Controller: GanttView }, { sequence: 90 });
export { GanttView };
