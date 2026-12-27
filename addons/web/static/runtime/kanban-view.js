(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  /** Kanban component with grouped record cards and object buttons. */
  class KanbanView extends runtime.ViewComponent {
    static get viewType() { return "kanban"; }

    onMounted() { this.load(); }

    load() {
      const token = this.renderToken;
      this.refreshRecords(token).then((data) => {
        if (!data) return;
        this.render();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    /** Group field: the arch's default_group_by, then the search groupby, then a candidate. */
    kanbanGroups() {
      const ir = this.props.irByType ? this.props.irByType.kanban : this.ir;
      const declared = ir && ir.attrs ? ir.attrs.default_group_by : null;
      if (declared && this.fields[declared]) return declared;
      const candidates = Object.keys(this.fields).filter((c) => {
        const t = this.fields[c].type;
        return t === "selection" || t === "many2one" || t === "boolean";
      });
      return this.search.groupby || candidates[0] || "id";
    }
    groupLabel(field, value) {
      return value == null || value === "" ? "None" : this.formatValue(field, value);
    }

    /**
     * Columns come from the server's selection metadata so every declared value
     * renders even when empty; other group fields fall back to record buckets.
     */
    kanbanColumns(group, records) {
      const meta = this.fields[group] || {};
      const declared = meta.type === "selection" && Array.isArray(meta.selection)
        && meta.selection.length ? meta.selection : null;
      if (!declared) {
        const buckets = new Map();
        for (const r of records) {
          const label = this.groupLabel(group, r[group]);
          if (!buckets.has(label)) buckets.set(label, []);
          buckets.get(label).push(r);
        }
        return Array.from(buckets, ([label, rows]) => ({ label: label, rows: rows }));
      }
      const options = declared.map((s) => Array.isArray(s)
        ? { key: String(s[0]), label: String(s[1] || s[0]) }
        : { key: String(s), label: String(s) });
      const columns = options.map((o) => ({ label: o.label, rows: [] }));
      const index = new Map(options.map((o, i) => [o.key, i]));
      const extra = new Map();
      for (const r of records) {
        const raw = r[group];
        const at = index.get(raw == null ? "" : String(raw));
        if (at !== undefined) { columns[at].rows.push(r); continue; }
        const label = this.groupLabel(group, raw);
        if (!extra.has(label)) extra.set(label, []);
        extra.get(label).push(r);
      }
      for (const [label, rows] of extra) columns.push({ label: label, rows: rows });
      return columns;
    }

    /** Card presentation hook; js_class renderers decorate without redefining the page. */
    cardDecoration(record, rec) { void record; void rec; return ""; }

    cardHtml(r) {
      const rec = new sdk.RecordProxy(this.model, r, this.client);
      const cards = this.irFieldNames("kanban") || [];
      const color = Number(r.color) || 0;
      const priority = Number(r.priority) || 0;
      const colorCls = color >= 1 && color <= 11 ? " o_kanban_color_" + color : "";
      const stars = priority > 0
        ? '<div class="o_kanban_priority" aria-label="Priority ' + priority + '">'
          + "\u2605".repeat(Math.min(5, priority)) + "</div>" : "";
      return '<div class="kanban-card o_kanban_card o_kanban_record' + colorCls
        + '" data-action="open" data-id="' + escapeHtml(r.id) + '">'
        + stars + "<strong>"
        + escapeHtml(rec.get("display_name") || "#" + r.id) + "</strong>"
        + cards.filter((f) => f !== "id" && f !== "name").map((f) =>
          '<div class="card-meta">' + escapeHtml(this.fieldLabel(f)) + ": "
          + escapeHtml(this.formatValue(f, r[f])) + "</div>").join("")
        + this.cardDecoration(r, rec)
        + '<div class="card-actions">' + this.visibleButtons("kanban", rec)
          .map((b) => {
            const button = this.buttonElement(b, r.id);
            return button ? button.outerHTML : "";
          }).join("") + "</div></div>";
    }

    html() {
      const group = this.kanbanGroups();
      const columns = this.kanbanColumns(group, this.props.state.records || []);
      let html = '<div class="kanban o_kanban_view">';
      if (!columns.length) html += window.jodooSDK.Shell.EmptyState.html("No records", "No cards to display.");
      for (const col of columns) {
        html += '<div class="kanban-col o_kanban_group"><div class="o_kanban_header"><h4>'
          + escapeHtml(col.label) + '</h4><span class="o_kanban_counter" aria-label="'
          + col.rows.length + ' records">' + col.rows.length + "</span></div>";
        for (const r of col.rows) html += this.cardHtml(r);
        html += "</div>";
      }
      return html + "</div>";
    }

    onAction(action, event, target) {
      if (action === "open") this.props.openForm(this.model, Number(target.dataset.id));
      else if (action === "object-button") this.invokeObjectButton(target, []);
      else if (action === "url-button") this.invokeUrlButton(target);
    }
  }

  runtime.KanbanView = KanbanView;
  runtime.viewRegistry.add("kanban", KanbanView, { sequence: 30 });
})();
