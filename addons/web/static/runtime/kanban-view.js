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

    kanbanGroups() {
      const candidates = Object.keys(this.fields).filter((c) => {
        const t = this.fields[c].type;
        return t === "selection" || t === "many2one" || t === "boolean";
      });
      return this.search.groupby || candidates[0] || "id";
    }
    groupLabel(field, value) {
      return value == null || value === "" ? "None" : this.formatValue(field, value);
    }

    html() {
      const group = this.kanbanGroups();
      const cards = this.irFieldNames("kanban") || [];
      const buckets = new Map();
      for (const r of this.props.state.records || []) {
        const key = this.groupLabel(group, r[group]);
        if (!buckets.has(key)) buckets.set(key, []);
        buckets.get(key).push(r);
      }
      let html = '<div class="kanban o_kanban_view">';
      if (!buckets.size) html += window.jodooSDK.Shell.EmptyState.html("No records", "No cards to display.");
      for (const [key, rows] of buckets.entries()) {
        html += '<div class="kanban-col o_kanban_group"><div class="o_kanban_header"><h4>'
          + escapeHtml(key) + "</h4></div>";
        for (const r of rows) {
          const rec = new sdk.RecordProxy(this.model, r, this.client);
          html += '<div class="kanban-card o_kanban_card" data-action="open" data-id="' + escapeHtml(r.id) + '"><strong>'
            + escapeHtml(rec.get("display_name") || "#" + r.id) + "</strong>"
            + cards.filter((f) => f !== "id" && f !== "name").map((f) =>
              '<div class="card-meta">' + escapeHtml(this.fieldLabel(f)) + ": "
              + escapeHtml(this.formatValue(f, r[f])) + "</div>").join("")
            + '<div class="card-actions">' + this.visibleButtons("kanban", rec)
              .map((b) => this.buttonHtml(b, r.id)).join("") + "</div></div>";
        }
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
