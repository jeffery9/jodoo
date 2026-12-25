(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  function chartGroups(view) {
    const primary = view.search.groupby || ("id" in view.fields ? "id" : Object.keys(view.fields)[0] || "id");
    return [primary].concat(view.search.groupby2 && view.search.groupby2 !== primary
      ? [view.search.groupby2] : []);
  }

  /** Bar chart component driven by read_group aggregates. */
  class GraphView extends runtime.ViewComponent {
    static get viewType() { return "graph"; }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      const groups = chartGroups(this);
      this.dataset.readGroup(this.model, groups, this.activeDomain(), this.aggregateSpec())
        .then((d) => {
          if (token !== this.renderToken) return;
          this.state.groups = d.groups || [];
          this.state.groupFields = groups;
          this.render();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    html() {
      const groups = this.state.groupFields || chartGroups(this);
      const rows = this.state.groups || [];
      const max = Math.max(1, ...rows.map((r) => Number(this.aggregateValue(r)) || 0));
      const label = this.search.aggregate === "__count" ? "Count" : this.search.aggregate;
      let svg = '<svg viewBox="0 0 640 260" class="chart" role="img" aria-label="Bar chart">';
      svg += '<rect x="0" y="0" width="640" height="260" fill="var(--surface)"/>';
      const width = rows.length ? Math.floor(560 / rows.length) : 560;
      rows.forEach((r, i) => {
        const value = Number(this.aggregateValue(r)) || 0;
        const h = Math.round((value / max) * 180);
        const key = groups.map((g) => this.groupLabel(g, r[g])).join(" / ");
        svg += '<rect class="o_graph_bar" x="' + (40 + i * width + 6) + '" y="' + (210 - h)
          + '" width="' + Math.max(8, width - 12) + '" height="' + h + '" fill="var(--odoo-purple)"/>';
        svg += '<text x="' + (40 + i * width + 8) + '" y="235" font-size="11" fill="var(--muted)">'
          + escapeHtml(key.slice(0, 12)) + "</text>";
      });
      svg += "</svg>";
      return "<h3>Graph by " + escapeHtml(groups.map((g) => this.fieldLabel(g)).join(" / "))
        + " (" + escapeHtml(label) + ")</h3>" + svg;
    }
    groupLabel(field, value) {
      return value == null || value === "" ? "None" : this.formatValue(field, value);
    }
  }

  /** Pivot table component driven by read_group aggregates. */
  class PivotView extends runtime.ViewComponent {
    static get viewType() { return "pivot"; }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      this.dataset.readGroup(this.model, chartGroups(this), this.activeDomain(), this.aggregateSpec())
        .then((d) => {
          if (token !== this.renderToken) return;
          this.state.groups = d.groups || [];
          this.state.groupFields = chartGroups(this);
          this.render();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    html() {
      const groups = this.state.groupFields || chartGroups(this);
      const label = this.search.aggregate === "__count" ? "Count" : this.search.aggregate;
      const body = (this.state.groups || []).map((r) => "<tr>" + groups.map((g) =>
        "<td>" + escapeHtml(r[g] == null || r[g] === "" ? "None" : this.formatValue(g, r[g])) + "</td>").join("")
        + "<td>" + escapeHtml(this.aggregateValue(r)) + "</td></tr>").join("");
      return "<h3>Pivot by " + escapeHtml(groups.map((g) => this.fieldLabel(g)).join(" / "))
        + '</h3><table><thead><tr>' + groups.map((g) =>
          "<th>" + escapeHtml(this.fieldLabel(g)) + "</th>").join("")
        + "<th>" + escapeHtml(label) + "</th></tr></thead><tbody>" + body + "</tbody></table>";
    }
  }

  /** Month-based calendar component. */
  class CalendarView extends runtime.ViewComponent {
    static get viewType() { return "calendar"; }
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
        this.state.dateField = field;
        this.render();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    html() {
      const field = this.state.dateField || this.dateField();
      if (!field) return "";
      const month = this.props.state.calendarMonth || new Date();
      const year = month.getFullYear(), mo = month.getMonth();
      const byDay = new Map();
      for (const r of this.props.state.records || []) {
        const day = String(r[field] || "").slice(0, 10);
        if (!day) continue;
        if (!byDay.has(day)) byDay.set(day, []);
        byDay.get(day).push(r.name || "#" + r.id);
      }
      const pad = (n) => (n < 10 ? "0" : "") + n;
      const prefix = year + "-" + pad(mo + 1) + "-";
      const days = new Date(year, mo + 1, 0).getDate();
      let html = '<div class="toolbar"><button type="button" data-action="prev">Prev</button>'
        + '<span class="pager">' + year + "-" + pad(mo + 1) + "</span>"
        + '<button type="button" data-action="next">Next</button></div><div class="calendar">';
      for (let d = 1; d <= days; d++) {
        const key = prefix + pad(d);
        html += '<div class="day"><span>' + d + "</span>" +
          (byDay.get(key) || []).map((n) => "<p>" + escapeHtml(n) + "</p>").join("") +
          "</div>";
      }
      return "<h3>Calendar (" + escapeHtml(field) + ")</h3>" + html + "</div>";
    }
    onAction(action) {
      const month = this.props.state.calendarMonth || new Date();
      const delta = action === "prev" ? -1 : 1;
      this.props.state.calendarMonth = new Date(month.getFullYear(), month.getMonth() + delta, 1);
      this.refreshActiveView();
    }
  }

  /** Dashboard summary component. */
  class DashboardView extends runtime.ViewComponent {
    static get viewType() { return "dashboard"; }
    onMounted() { this.load(); }
    load() {
      const token = this.renderToken;
      this.dataset.searchRead(this.model, this.activeDomain(), this.visibleFieldNames().slice(0, 4), "", 5, 0)
        .then((d) => {
          if (token !== this.renderToken) return;
          this.state.data = d;
          this.render();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }
    html() {
      const d = this.state.data || { total: 0, records: [] };
      return '<div class="apps">' +
        '<div class="card"><h3>' + escapeHtml(this.model) + "</h3><p>" +
        escapeHtml(d.total) + " records</p></div>" +
        (d.records || []).map((r) => '<div class="card"><h3>' +
          escapeHtml(r.name || "#" + r.id) + "</h3></div>").join("") + "</div>";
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
})();
