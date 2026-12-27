(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** List component with sorting, paging, grouping, aggregates, selection and actions. */
  class ListView extends runtime.ViewComponent {
    static get viewType() { return "list"; }

    constructor(props, env) {
      super(props, env);
      this.delegate("change", "input", (event, input) => {
        if (input.dataset.id !== undefined || input.dataset.action === "select-all")
          this.syncToolbar();
      });
    }

    render() {
      super.render();
      this.syncToolbar();
      return this;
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
      this.emit("selection-change", { ids: ids });
    }

    onMounted() { this.load(); }

    load() {
      const token = this.renderToken;
      const groups = this.search.groupby
        ? [this.search.groupby].concat(this.search.groupby2 ? [this.search.groupby2] : []) : [];
      if (groups.length) return this.loadGroups(groups, token);
      return this.refreshRecords(token).then((data) => {
        if (!data || !runtime.viewRegistry.find("list")) return;
        this.state.mode = "records";
        this.state.groups = [];
        this.render();
      });
    }

    loadGroups(groups, token) {
      return this.dataset.readGroup(this.model, groups, this.activeDomain(), this.aggregateSpec())
        .then((d) => {
          if (token !== this.renderToken) return;
          this.state.mode = "groups";
          this.state.groups = d.groups || [];
          this.state.groupFields = groups;
          this.render();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    html() {
      if (this.state.mode === "groups") return this.groupsHtml();
      return this.recordsHtml();
    }

    groupsHtml() {
      const groups = this.state.groupFields || [];
      const head = groups.map((g) => "<th>" + escapeHtml(this.fieldLabel(g)) + "</th>").join("");
      const label = this.search.aggregate === "__count" ? "Count" : this.search.aggregate;
      const expanded = this.props.state.expandedGroups;
      let html = '<div class="o_list_view"><table class="o_list_table"><thead><tr>'
        + head + "<th>" + escapeHtml(label) + "</th><th></th></tr></thead><tbody>";
      for (const r of this.state.groups) {
        const key = groups.map((g) => this.formatValue(g, r[g])).join(" / ");
        const open = expanded.has(key);
        html += '<tr class="group-row o_group_row" data-action="expand" data-key="'
          + escapeHtml(key) + '">' + groups.map((g) =>
          "<td>" + escapeHtml(this.formatValue(g, r[g])) + "</td>").join("")
          + '<td class="o_list_count">' + escapeHtml(this.aggregateValue(r)) + "</td>"
          + '<td><button type="button" class="o_group_toggle" data-action="expand" data-key="'
          + escapeHtml(key) + '" aria-label="' + (open ? "Collapse" : "Expand") + '">'
          + (open ? "\u25BE" : "\u25B8") + "</button></td></tr>";
        if (open)
          html += '<tr class="group-items" data-key="' + escapeHtml(key)
            + '" data-domain="' + escapeHtml(JSON.stringify(r.__domain || []))
            + '"><td colspan="' + (groups.length + 2) + '"><div class="skeleton"><div class="skeleton-line"></div></div></td></tr>';
      }
      return html + "</tbody></table></div>";
    }

    recordsHtml() {
      const records = this.props.state.records || [];
      const cols = this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8);
      const order = this.search.order;
      const arrow = (c) => order === c
        ? '<span class="o_sort_arrow">▲</span>'
        : (order === c + " desc" ? '<span class="o_sort_arrow">▼</span>' : "");
      const head = cols.map((c) =>
        '<th data-action="sort" data-sort="' + escapeHtml(c) + '">'
        + escapeHtml(this.fieldLabel(c)) + arrow(c) + "</th>").join("");
      const body = records.length ? records.map((r) =>
        '<tr class="o_data_row" data-action="edit" data-id="' + escapeHtml(r.id) + '">'
        + '<td class="o_list_record_selector"><input type="checkbox" data-action="select-row" data-id="'
        + escapeHtml(r.id) + '" aria-label="Select record ' + escapeHtml(r.id) + '"></td>' +
        cols.map((c) => "<td>" + escapeHtml(this.formatValue(c, r[c])) + "</td>").join("") +
        '<td class="o_list_record_actions">'
        + this.visibleButtons("list", r).map((b) => {
          const button = this.buttonElement(b, r.id);
          return button ? button.outerHTML : "";
        }).join("") + "</td></tr>").join("")
        : '<tr><td colspan="' + (cols.length + 2) + '">'
          + window.jodooSDK.Shell.EmptyState.html("No records",
            "Adjust search filters or create a new record.") + "</td></tr>";
      return '<div class="o_list_view"><table class="o_list_table"><thead><tr>'
        + '<th class="o_list_record_selector"><input type="checkbox" data-action="select-all"'
        + ' id="select-all" aria-label="Select all records"></th>'
        + head + '<th class="o_list_record_actions"></th></tr></thead><tbody>'
        + body + "</tbody></table></div>";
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
          this.render();
          this.loadGroupItems();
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
      this.el.querySelectorAll("tr.group-items").forEach((el) => {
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
            const row = runtime.dom.create("tr", { class: "o_data_row",
              "data-action": "edit", "data-id": String(rec.id) });
            for (const c of cols)
              row.appendChild(runtime.dom.create("td",
                { text: this.formatValue(c, rec[c]) }));
            row.appendChild(runtime.dom.create("td", { class: "o_list_record_actions" }));
            tbody.appendChild(row);
          }
          table.appendChild(tbody);
          runtime.dom.replace(el, [runtime.dom.create("td",
            { colspan: String(groups.length + 2) }, [table])]);
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
      });
    }

    /** Exports the selected records (or all view records when no ids are passed). */
    exportCsv(ids) {
      const cols = this.irFieldNames("list") || this.visibleFieldNames().slice(0, 8);
      const quote = (v) => '"' + String(v == null ? "" : v).replace(/"/g, '""') + '"';
      const selected = Array.isArray(ids) ? ids.map(Number) : null;
      const rows = selected
        ? (this.props.state.records || []).filter((r) => selected.includes(Number(r.id)))
        : (this.props.state.records || []);
      const lines = [cols.map((c) => quote(this.fieldLabel(c))).join(",")];
      for (const row of rows)
        lines.push(cols.map((c) => quote(this.formatValue(c, row[c]))).join(","));
      this.emit("download", { filename: this.model + ".csv",
        content: "\uFEFF" + lines.join("\r\n") + "\r\n", mime: "text/csv" });
    }
  }

  runtime.ListView = ListView;
  runtime.viewRegistry.add("list", ListView, { sequence: 10 });
})();
