import { ViewComponent } from "./view.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** List component with sorting, paging, grouping, aggregates, selection and actions. */
  class ListView extends ViewComponent {
    static get viewType() { return "list"; }
    static get template() { return "web.ListView"; }

    constructor(props, env) {
      super(props, env);
      this.state = this.useState({ mode: "records", groups: [], groupFields: [] });
      this._listState = this.useState({ expandedRevision: 0 });
      this._groupRecords = [];
      this.useEffect(() => {
        if (this._listState.expandedRevision > 0) this.loadGroupItems();
      }, () => [this._listState.expandedRevision]);
      this.delegate("change", "input", (event, input) => {
        if (input.dataset.id !== undefined || input.dataset.action === "select-all")
          this.syncToolbar();
      });
    }

    /** Keeps row highlight, select-all and the shell selection in sync after every render. */
    afterRender() {
      this.syncToolbar();
      if (this.state.mode === "groups" && !this._groupLoadPending
          && this.props.state.expandedGroups.size
          && this.el && this.el.querySelector("tr.group-items .skeleton"))
        this.loadGroupItems();
    }

    /** Select -> Act: highlight selected rows and publish the selection to the shell. */
    syncToolbar() {
      if (!this.el) return;
      const ids = this.selectedIds(this.el);
      const selected = new Set(ids);
      this.el.querySelectorAll("tr.o_data_row").forEach((row) => {
        row.classList.toggle("selected", selected.has(Number(row.dataset.id)));
      });
      const all = this.el.querySelector('input[data-action="select-all"]');
      if (all) {
        const rows = this.el.querySelectorAll("input[data-id]");
        all.checked = rows.length > 0 && ids.length === rows.length;
        all.indeterminate = ids.length > 0 && ids.length < rows.length;
      }
      const key = ids.join(",");
      if (key !== this._selectionKey) {
        this._selectionKey = key;
        const emit = () => this.emit("selection-change", { ids: ids });
        const reactive = globalThis.jodooSDK && globalThis.jodooSDK.Reactive;
        if (reactive && typeof reactive.untrack === "function") reactive.untrack(emit);
        else emit();
      }
    }

    onMounted() { this.load(); }

    load() {
      const token = this.renderToken;
      this._groupRecords = [];
      const groups = this.search.groupby
        ? [this.search.groupby].concat(this.search.groupby2 ? [this.search.groupby2] : []) : [];
      if (groups.length) return this.loadGroups(groups, token);
      return this.refreshRecords(token).then((data) => {
        if (!data || !runtime.viewRegistry.find("list")) return;
        this.state.mode = "records";
        this.state.groups = [];
      });
    }

    loadGroups(groups, token) {
      return this.dataset.readGroup(this.model, groups, this.activeDomain(), this.aggregateSpec())
        .then((d) => {
          if (token !== this.renderToken) return;
          this.state.mode = "groups";
          this.state.groups = d.groups || [];
          this.state.groupFields = groups;
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    listColumns() {
      return this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8);
    }

    sortArrowText(column) {
      const order = this.search.order;
      if (order === column) return "\u25b2";
      return order === column + " desc" ? "\u25bc" : "";
    }

    groupAggregateLabel() {
      return this.search.aggregate === "__count" ? "Count" : this.search.aggregate;
    }

    groupValue(field, value) {
      return value === null || value === undefined || value === ""
        ? "Undefined" : this.formatValue(field, value);
    }

    groupKey(row) {
      const groups = this.state.groupFields || [];
      return groups.map((g) => this.groupValue(g, row[g])).join(" / ");
    }

    isGroupExpanded(key) {
      const revision = this._listState.expandedRevision;
      const expanded = this.props.state.expandedGroups;
      return revision >= 0 && Boolean(expanded && expanded.has(key));
    }

    groupDomain(row) {
      return JSON.stringify(row.__domain || []);
    }

    recordRows() {
      return this.props.state.records || [];
    }

    recordButtons(record) {
      const id = record && record.id;
      return this.visibleButtons("list", record)
        .map((b) => this.buttonDescriptor(b, id)).filter(Boolean);
    }

    onAction(action, event, target) {
      const state = this.props.state;
      switch (action) {
        case "select-row":
          break;
        case "new":
          this.props.openForm(this.model, null);
          break;
        case "ungroup":
          this.search.setGroupBy(null);
          this.search.setGroupBy2(null);
          this.refreshActiveView();
          break;
        case "expand": {
          const key = target.dataset.key;
          if (state.expandedGroups.has(key)) state.expandedGroups.delete(key);
          else state.expandedGroups.add(key);
          this._listState.expandedRevision += 1;
          break;
        }
        case "object-button":
          this.invokeObjectButton(target, this.selectedIds(this.el));
          break;
        case "url-button":
          this.invokeUrlButton(target);
          break;
        case "detail": {
          const rec = state.records.find((r) => String(r.id) === target.dataset.id);
          if (!rec) break;
          const cols = this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8);
          const rows = cols.map((c) => runtime.dom.create("p", {}, [
            runtime.dom.create("strong", { text: this.fieldLabel(c) + ":" }),
            runtime.dom.text(" " + this.formatValue(c, rec[c]))
          ]));
          this.service("drawer").open(rec.name || "#" + rec.id, rows);
          break;
        }
        case "edit":
          this.props.openForm(this.model, Number(target.dataset.id));
          break;
        case "delete-selected": {
          const ids = this.selectedIds(this.el);
          if (!ids.length) return this.notify("No records selected", "warn");
          this.dataset.callKw(this.model, "unlink", [ids], {}).then(() => {
            this.notify("Deleted " + ids.length + " record(s)", "ok");
            this.refreshActiveView();
          }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
          break;
        }
        case "export-csv":
          this.exportCsv(this.selectedIds(this.el));
          break;
        case "page-prev":
          this.search.setOffset(Math.max(0, this.search.offset - this.search.limit));
          this.refreshActiveView();
          break;
        case "page-next":
          if (this.search.offset + this.search.limit < state.total)
            this.search.setOffset(this.search.offset + this.search.limit);
          this.refreshActiveView();
          break;
        case "sort": {
          const c = target.dataset.sort;
          this.search.setOrder(this.search.order === c ? c + " desc"
            : (this.search.order === c + " desc" ? "" : c));
          this.refreshActiveView();
          break;
        }
        case "select-all":
          this.el.querySelectorAll("input[data-id]").forEach((el) => { el.checked = target.checked; });
          this.syncToolbar();
          break;
        default:
          break;
      }
    }

    loadGroupItems() {
      const token = this.renderToken;
      const groups = this.state.groupFields || [];
      const targets = this.el ? Array.from(this.el.querySelectorAll("tr.group-items")) : [];
      if (!targets.length) return;
      this._groupLoadPending = targets.length;
      const done = () => {
        if (token === this.renderToken) this._groupLoadPending = Math.max(0, this._groupLoadPending - 1);
      };
      targets.forEach((el) => {
        const domain = JSON.parse(el.dataset.domain || "[]");
        const key = el.dataset.key;
        this.dataset.searchRead(this.model, domain,
          this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8), "", 50, 0).then((data) => {
          if (token !== this.renderToken) return;
          const cols = this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8);
          if (this.fields.active && cols.indexOf("active") < 0) cols.push("active");
          const table = runtime.dom.create("table", { class: "o_list_table inner-table" });
          const tbody = runtime.dom.create("tbody");
          for (const rec of data.records || []) {
            this._groupRecords.push(rec);
            const row = runtime.dom.create("tr", { class: "o_data_row",
              "data-action": "edit", "data-id": String(rec.id) });
            row.appendChild(runtime.dom.create("td", { class: "o_list_record_selector" }, [
              runtime.dom.create("input", { type: "checkbox", "data-action": "select-row",
                "data-id": String(rec.id), "aria-label": "Select record " + rec.id })
            ]));
            for (const c of cols)
              row.appendChild(runtime.dom.create("td",
                { text: this.formatValue(c, rec[c]) }));
            row.appendChild(runtime.dom.create("td", { class: "o_list_record_actions" }));
            tbody.appendChild(row);
          }
          table.appendChild(tbody);
          runtime.dom.replace(el, [runtime.dom.create("td",
            { colspan: String(groups.length + 3) }, [table])]);
          if (typeof this.syncToolbar === "function") this.syncToolbar();
          done();
        }).catch((e) => {
          done();
          this.notify(e && e.message ? e.message : e, "error");
        });
      });
    }

    /** Exports the selected records (or all view records when no ids are passed). */
    exportCsv(ids) {
      const cols = this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8);
      const quote = (v) => '"' + String(v == null ? "" : v).replace(/"/g, '""') + '"';
      const selected = Array.isArray(ids) ? ids.map(Number) : null;
      const source = [];
      const seen = new Set();
      for (const rec of (this.props.state.records || []).concat(this._groupRecords || [])) {
        if (!rec || seen.has(Number(rec.id))) continue;
        seen.add(Number(rec.id));
        source.push(rec);
      }
      const rows = selected
        ? source.filter((r) => selected.includes(Number(r.id)))
        : source;
      const lines = [cols.map((c) => quote(this.fieldLabel(c))).join(",")];
      for (const row of rows)
        lines.push(cols.map((c) => quote(this.formatValue(c, row[c]))).join(","));
      this.emit("download", { filename: this.model + ".csv",
        content: "\uFEFF" + lines.join("\r\n") + "\r\n", mime: "text/csv" });
    }
  }

  runtime.ListView = ListView;
  runtime.viewRegistry.add("list", ListView, { sequence: 10 });
export { ListView };
