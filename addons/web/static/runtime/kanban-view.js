import * as sdk from "../sdk/index.js";
import { ViewComponent } from "./view.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** Kanban component with grouped record cards and object buttons. */
  class KanbanView extends ViewComponent {
    static get viewType() { return "kanban"; }
    static get template() { return "web.KanbanView"; }

    constructor(props, env) {
      super(props, env);
      this._kanbanState = this.useState({ recordsRevision: 0 });
    }

    onMounted() { this.load(); }

    load() {
      const token = this.renderToken;
      this.refreshRecords(token).then((data) => {
        if (!data) return;
        this._kanbanState.recordsRevision += 1;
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

    recordFor(r) {
      return new sdk.RecordProxy(this.model, r, this.client);
    }

    cardClass(r) {
      const color = Number(r.color) || 0;
      const colorCls = color >= 1 && color <= 11 ? " o_kanban_color_" + color : "";
      return "kanban-card o_kanban_card o_kanban_record" + colorCls;
    }

    cardPriority(r) { return Number(r.priority) || 0; }

    cardStars(r) {
      return "\u2605".repeat(Math.min(5, this.cardPriority(r)));
    }

    cardTitle(r) {
      const rec = this.recordFor(r);
      return rec.get("display_name") || "#" + r.id;
    }

    cardMeta(r) {
      const cards = this.irFieldNames("kanban") || [];
      return cards.filter((f) => f !== "id" && f !== "name").map((f) => ({
        label: this.fieldLabel(f), value: this.formatValue(f, r[f])
      }));
    }

    /** Trusted decoration markup returned by js_class cardDecoration hooks. */
    cardDecorationMarkup(r) {
      const markup = this.cardDecoration(r, this.recordFor(r));
      return runtime.markSafe(markup == null ? "" : markup);
    }

    cardButtons(r) {
      return this.visibleButtons("kanban", this.recordFor(r))
        .map((b) => this.buttonDescriptor(b, r.id)).filter(Boolean);
    }

    columns() {
      const revision = this._kanbanState.recordsRevision;
      const group = this.kanbanGroups();
      return this.kanbanColumns(group, revision >= 0 ? (this.props.state.records || []) : []);
    }

    onAction(action, event, target) {
      if (action === "open") this.props.openForm(this.model, Number(target.dataset.id));
      else if (action === "object-button") this.invokeObjectButton(target, []);
      else if (action === "url-button") this.invokeUrlButton(target);
    }
  }

  runtime.KanbanView = KanbanView;
  runtime.viewRegistry.add("kanban", KanbanView, { sequence: 30 });
export { KanbanView };
