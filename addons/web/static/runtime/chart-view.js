import { ViewComponent } from "./view.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  function chartGroups(view) {
    const primary = view.search.groupby || ("id" in view.fields ? "id" : Object.keys(view.fields)[0] || "id");
    return [primary].concat(view.search.groupby2 && view.search.groupby2 !== primary
      ? [view.search.groupby2] : []);
  }

  /** Bar chart component driven by read_group aggregates. */
  class GraphView extends ViewComponent {
    static get viewType() { return "graph"; }
    static get template() { return "web.GraphView"; }
    constructor(props, env) {
      super(props, env);
      this._chartState = this.useState({ groups: [], groupFields: null });
    }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      const groups = chartGroups(this);
      this.dataset.readGroup(this.model, groups, this.activeDomain(), this.aggregateSpec())
        .then((d) => {
          if (token !== this.renderToken) return;
          this._chartState.groups = d.groups || [];
          this._chartState.groupFields = groups;
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    graphFields() {
      return this._chartState.groupFields || chartGroups(this);
    }
    groupLabelsText() {
      return this.graphFields().map((g) => this.fieldLabel(g)).join(" / ");
    }
    aggregateLabel() {
      return this.search.aggregate === "__count" ? "Count" : this.search.aggregate;
    }
    bars() {
      const groups = this.graphFields();
      const rows = this._chartState.groups || [];
      const max = Math.max(1, ...rows.map((r) => Number(this.aggregateValue(r)) || 0));
      const width = rows.length ? Math.floor(560 / rows.length) : 560;
      return rows.map((r, i) => {
        const value = Number(this.aggregateValue(r)) || 0;
        const h = Math.round((value / max) * 180);
        const key = groups.map((g) => this.groupLabel(g, r[g])).join(" / ");
        return { x: 40 + i * width + 6, y: 210 - h,
          width: Math.max(8, width - 12), height: h,
          textX: 40 + i * width + 8, text: key.slice(0, 12) };
      });
    }
    groupLabel(field, value) {
      return value == null || value === "" ? "None" : this.formatValue(field, value);
    }
  }

  /** Pivot table component driven by read_group aggregates. */
  class PivotView extends ViewComponent {
    static get viewType() { return "pivot"; }
    static get template() { return "web.PivotView"; }
    constructor(props, env) {
      super(props, env);
      this._pivotState = this.useState({ groups: [], groupFields: null });
    }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      this.dataset.readGroup(this.model, chartGroups(this), this.activeDomain(), this.aggregateSpec())
        .then((d) => {
          if (token !== this.renderToken) return;
          this._pivotState.groups = d.groups || [];
          this._pivotState.groupFields = chartGroups(this);
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    pivotFields() {
      return this._pivotState.groupFields || chartGroups(this);
    }
    groupLabelsText() {
      return this.pivotFields().map((g) => this.fieldLabel(g)).join(" / ");
    }
    aggregateLabel() {
      return this.search.aggregate === "__count" ? "Count" : this.search.aggregate;
    }
    pivotRows() {
      return this._pivotState.groups || [];
    }
    cellValue(field, row) {
      return row[field] == null || row[field] === "" ? "None" : this.formatValue(field, row[field]);
    }
  }

  /** Month-based calendar component. */
  class CalendarView extends ViewComponent {
    static get viewType() { return "calendar"; }
    static get template() { return "web.CalendarView"; }
    constructor(props, env) {
      super(props, env);
      this._calendarState = this.useState({ dateField: null, records: [] });
    }
    onMounted() { this.load(); }
    dateField() {
      return Object.keys(this.fields).find((c) => {
        const t = this.fields[c].type; return t === "date" || t === "datetime";
      });
    }
    load() {
      const field = this.dateField();
      if (!field) return this.notify("No date field for calendar view", "warn");
      const token = this.renderToken;
      this.refreshRecords(token).then((data) => {
        if (!data) return;
        this._calendarState.dateField = field;
        this._calendarState.records = data.records || [];
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    calendarField() {
      return this._calendarState.dateField || this.dateField();
    }
    monthInfo() {
      const stored = this.props.state.calendarMonth;
      if (stored && Number.isFinite(stored.year) && Number.isFinite(stored.month))
        return { year: stored.year, month: stored.month };
      const now = new Date();
      return { year: now.getFullYear(), month: now.getMonth() };
    }
    monthLabel(month) {
      const pad = (n) => (n < 10 ? "0" : "") + n;
      return month.year + "-" + pad(month.month + 1);
    }
    calendarDays() {
      const field = this.calendarField();
      if (!field) return [];
      const month = this.monthInfo();
      const pad = (n) => (n < 10 ? "0" : "") + n;
      const byDay = new Map();
      for (const r of this._calendarState.records || []) {
        const day = String(r[field] || "").slice(0, 10);
        if (!day) continue;
        if (!byDay.has(day)) byDay.set(day, []);
        byDay.get(day).push(r.name || "#" + r.id);
      }
      const prefix = month.year + "-" + pad(month.month + 1) + "-";
      const days = new Date(month.year, month.month + 1, 0).getDate();
      const out = [];
      for (let d = 1; d <= days; d++) {
        const key = prefix + pad(d);
        out.push({ number: d, entries: byDay.get(key) || [] });
      }
      return out;
    }
    onAction(action) {
      const month = this.monthInfo();
      const delta = action === "prev" ? -1 : 1;
      const next = new Date(month.year, month.month + delta, 1);
      this.props.state.calendarMonth = { year: next.getFullYear(), month: next.getMonth() };
      this.refreshActiveView();
    }
  }

  /** Dashboard summary component. */
  class DashboardView extends ViewComponent {
    static get viewType() { return "dashboard"; }
    static get template() { return "web.DashboardView"; }
    constructor(props, env) {
      super(props, env);
      this._dashboardState = this.useState({ data: null });
    }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      this.dataset.searchRead(this.model, this.activeDomain(), this.visibleFieldNames().slice(0, 4), "", 5, 0)
        .then((d) => {
          if (token !== this.renderToken) return;
          this._dashboardState.data = d;
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    dashTotal() {
      return (this._dashboardState.data || { total: 0 }).total;
    }
    dashRecords() {
      return (this._dashboardState.data || { records: [] }).records || [];
    }
    recordLabel(r) {
      return r.name || "#" + r.id;
    }
  }

  runtime.GraphView = GraphView;
  runtime.PivotView = PivotView;
  runtime.CalendarView = CalendarView;
  runtime.DashboardView = DashboardView;
  runtime.viewRegistry.add("graph", GraphView, { sequence: 40 });
  runtime.viewRegistry.add("pivot", PivotView, { sequence: 50 });
  runtime.viewRegistry.add("calendar", CalendarView, { sequence: 60 });
  runtime.viewRegistry.add("dashboard", DashboardView, { sequence: 70 });
export { GraphView, PivotView, CalendarView, DashboardView };
