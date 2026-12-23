(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Control/search panel component backed by the SearchManager semantic SDK. */
  class SearchView extends runtime.ViewComponent {
    static get viewType() { return "search"; }

    html() {
      const search = this.search;
      const filters = search.spec.filters;
      const groupbys = search.spec.groupbys;
      const active = search.activeFilters;
      return '<input id="search-input" data-action="apply" placeholder="Search..." value="'
        + escapeHtml(search.text) + '">' +
        '<button type="button" id="search-apply" data-action="apply">Search</button>' +
        filters.map((f) =>
          '<button type="button" class="chip' + (active.includes(f.name) ? " active" : "") + '"'
          + ' data-action="filter" data-filter="' + escapeHtml(f.name) + '">'
          + escapeHtml(f.string) + "</button>").join("") +
        (active.length || search.text ? '<button type="button" id="clear-search" data-action="clear">Clear</button>' : "") +
        '<select id="group-by" data-action="group-by"><option value="">Group by</option>' +
        groupbys.map((g) =>
          '<option value="' + escapeHtml(g.name) + '"' + (search.groupby === g.name ? " selected" : "") + ">"
          + escapeHtml(g.string) + "</option>").join("") + '</select>' +
        '<select id="group-by2" data-action="group-by2"><option value="">Then by</option>' +
        groupbys.map((g) =>
          '<option value="' + escapeHtml(g.name) + '"' + (search.groupby2 === g.name ? " selected" : "") + ">"
          + escapeHtml(g.string) + "</option>").join("") + '</select>' +
        '<select id="view-aggregate" data-action="aggregate">'
        + this.aggregateOptions().map((o) =>
          '<option value="' + escapeHtml(o.value) + '"' + (search.aggregate === o.value ? " selected" : "") + ">"
          + escapeHtml(o.label) + "</option>").join("") + '</select>' +
        '<select id="page-size" data-action="page-size">' + [20, 50, 100].map((n) =>
          '<option value="' + n + '"' + (search.limit === n ? " selected" : "") + ">" + n + "</option>")
          .join("") + "</select>";
    }

    onAction(action, event, target) {
      const search = this.search;
      switch (action) {
        case "apply":
          search.setText((document.getElementById("search-input") || {}).value || "");
          this.refreshActiveView();
          break;
        case "filter":
          search.toggleFilter(target.dataset.filter);
          this.refreshActiveView();
          break;
        case "clear":
          search.reset();
          this.refreshActiveView();
          break;
        case "group-by":
          search.setGroupBy(target.value);
          this.refreshActiveView();
          break;
        case "group-by2":
          search.setGroupBy2(target.value);
          this.refreshActiveView();
          break;
        case "aggregate":
          search.setAggregate(target.value);
          this.refreshActiveView();
          break;
        case "page-size":
          search.setLimit(Number(target.value));
          this.refreshActiveView();
          break;
        default:
          break;
      }
    }
  }

  runtime.SearchView = SearchView;
  runtime.viewRegistry.add("search", SearchView, { sequence: 5 });
})();
