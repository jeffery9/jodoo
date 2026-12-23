(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Control/search panel component backed by the SearchManager semantic SDK. */
  class SearchView extends runtime.ViewComponent {
    static get viewType() { return "search"; }

    groupByLabel(name) {
      const found = this.search.spec.groupbys.find((g) => g.name === name);
      return found ? found.string : name;
    }

    /** Odoo-style facet, filters and group-by dropdown control panel. */
    html() {
      const search = this.search;
      const filters = search.spec.filters;
      const groupbys = search.spec.groupbys;
      const active = search.activeFilters;
      const facet = (label, value, attr) => '<span class="o_searchview_facet">'
        + '<span class="o_facet_label">' + escapeHtml(label) + '</span>'
        + '<span class="o_facet_value">' + escapeHtml(value) + '</span>'
        + '<button type="button" class="o_facet_remove" ' + attr
        + ' aria-label="Remove ' + escapeHtml(label) + '">×</button></span>';
      let facets = "";
      if (search.text) facets += facet("Search", search.text, 'data-action="clear-text"');
      for (const name of active) {
        const found = filters.find((f) => f.name === name);
        const label = found ? found.string : name;
        facets += facet(label, label,
          'data-action="filter" data-filter="' + escapeHtml(name) + '"');
      }
      if (search.groupby)
        facets += facet("Group By", this.groupByLabel(search.groupby), 'data-action="clear-group-by"');
      if (search.groupby2)
        facets += facet("Then By", this.groupByLabel(search.groupby2), 'data-action="clear-group-by"');
      let previousSeparator = "";
      const filterItems = filters.map((f) => {
        const divider = previousSeparator && previousSeparator !== f.separator
          ? '<div class="o_dropdown_divider"></div>' : "";
        previousSeparator = f.separator;
        return divider + '<button type="button" class="chip'
          + (active.includes(f.name) ? " active" : "") + '"'
          + ' data-action="filter" data-filter="' + escapeHtml(f.name) + '">'
          + escapeHtml(f.string) + "</button>";
      }).join("");
      const groupItems = groupbys.map((g) =>
        '<button type="button" class="chip' + (search.groupby === g.name ? " active" : "") + '"'
        + ' data-action="group-by" data-value="' + escapeHtml(g.name) + '">'
        + escapeHtml(g.string) + "</button>").join("");
      const group2Items = groupbys.map((g) =>
        '<button type="button" class="chip' + (search.groupby2 === g.name ? " active" : "") + '"'
        + ' data-action="group-by2" data-value="' + escapeHtml(g.name) + '">'
        + escapeHtml(g.string) + "</button>").join("");
      const favorites = search.favorites.map((f) =>
        '<div class="o_favorite_entry' + (search.activeFavorite === f.id ? " active" : "") + '">'
        + '<button type="button" class="chip' + (search.activeFavorite === f.id ? " active" : "") + '"'
        + ' data-action="favorite" data-favorite="' + escapeHtml(f.id) + '">'
        + escapeHtml(f.name) + "</button>"
        + (f.arch ? "" : '<button type="button" class="o_favorite_remove"'
          + ' data-action="favorite-remove" data-favorite="' + escapeHtml(f.id) + '"'
          + ' aria-label="Remove ' + escapeHtml(f.name) + '">\u00d7</button>')
        + "</div>").join("");
      return '<div class="o_searchview">' +
        '<input id="search-input" class="o_searchview_input" data-action="apply" placeholder="Search..." value="'
        + escapeHtml(search.text) + '">' +
        '<span class="o_searchview_facets">' + facets + '</span>' +
        '<button type="button" id="search-apply" data-action="apply">Search</button>' +
        '<details class="o_dropdown o_filters_menu"><summary>Filters</summary><div class="o_dropdown_menu">'
        + filterItems + '</div></details>' +
        '<details class="o_dropdown o_group_by_menu"><summary>Group By</summary><div class="o_dropdown_menu">'
        + groupItems + '<div class="o_dropdown_divider"></div>' + group2Items + '</div></details>' +
        '<details class="o_dropdown o_favorites_menu"><summary>Favorites</summary><div class="o_dropdown_menu">'
        + (favorites || '<div class="o_favorite_empty">No favorites yet</div>')
        + '<div class="o_dropdown_divider"></div>'
        + '<div class="o_favorite_save"><input type="text" class="o_favorite_name"'
        + ' placeholder="Favorite name" aria-label="Favorite name">'
        + '<button type="button" class="chip" data-action="favorite-save">Save current search</button>'
        + '</div></div></details>' +
        '<select id="view-aggregate" data-action="aggregate" aria-label="Aggregate">'
        + this.aggregateOptions().map((o) =>
          '<option value="' + escapeHtml(o.value) + '"' + (search.aggregate === o.value ? " selected" : "") + ">"
          + escapeHtml(o.label) + "</option>").join("") + '</select>' +
        '<select id="page-size" data-action="page-size" aria-label="Rows per page">'
        + [20, 50, 100].map((n) =>
          '<option value="' + n + '"' + (search.limit === n ? " selected" : "") + ">" + n + "</option>")
          .join("") + "</select>" +
        (active.length || search.text || search.groupby
          ? '<button type="button" id="clear-search" data-action="clear">Clear</button>' : "") +
        '</div>';
    }

    menuValue(target) {
      return target.dataset && target.dataset.value !== undefined ? target.dataset.value : target.value;
    }

    closeDropdown(target) {
      const menu = target.closest ? target.closest("details.o_dropdown") : null;
      if (menu) menu.removeAttribute("open");
    }

    onAction(action, event, target) {
      const search = this.search;
      switch (action) {
        case "apply":
          search.setText((document.getElementById("search-input") || {}).value || "");
          this.refreshActiveView();
          break;
        case "clear-text":
          search.setText("");
          this.refreshActiveView();
          break;
        case "filter":
          search.toggleFilter(target.dataset.filter);
          this.closeDropdown(target);
          this.refreshActiveView();
          break;
        case "clear":
          search.reset();
          this.refreshActiveView();
          break;
        case "clear-group-by":
          search.setGroupBy(null);
          search.setGroupBy2(null);
          this.refreshActiveView();
          break;
        case "group-by":
          search.setGroupBy(this.menuValue(target));
          this.closeDropdown(target);
          this.refreshActiveView();
          break;
        case "group-by2":
          search.setGroupBy2(this.menuValue(target));
          this.closeDropdown(target);
          this.refreshActiveView();
          break;
        case "aggregate":
          search.setAggregate(this.menuValue(target));
          this.refreshActiveView();
          break;
        case "page-size":
          search.setLimit(Number(this.menuValue(target)));
          this.refreshActiveView();
          break;
        case "favorite":
          if (search.applyFavorite(target.dataset.favorite)) {
            this.closeDropdown(target);
            this.refreshActiveView();
          }
          break;
        case "favorite-remove":
          search.removeFavorite(target.dataset.favorite);
          this.closeDropdown(target);
          this.refreshActiveView();
          break;
        case "favorite-save": {
          const input = this.el && this.el.querySelector(".o_favorite_name");
          const name = input ? input.value : "";
          const id = search.saveFavorite(name);
          if (!id) {
            const warn = this.props.notify || this.notify;
            warn.call(this, "Favorite name is required", "warn");
          } else {
            this.closeDropdown(target);
            this.refreshActiveView();
          }
          break;
        }
        default:
          break;
      }
    }
  }

  runtime.SearchView = SearchView;
  runtime.viewRegistry.add("search", SearchView, { sequence: 5 });
})();
