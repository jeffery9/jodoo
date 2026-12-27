(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Control/search panel component backed by the SearchManager semantic SDK. */
  class SearchView extends runtime.ViewComponent {
    static get viewType() { return "search"; }
    static get template() { return "web.SearchView"; }

    groupByLabel(name) {
      const found = this.search.spec.groupbys.find((g) => g.name === name);
      return found ? found.string : name;
    }

    facetHtml(label, value, attr) {
      return '<span class="o_searchview_facet">'
        + '<span class="o_facet_label">' + escapeHtml(label) + '</span>'
        + '<span class="o_facet_value">' + escapeHtml(value) + '</span>'
        + '<button type="button" class="o_facet_remove" ' + attr
        + ' aria-label="Remove ' + escapeHtml(label) + '">\u00d7</button></span>';
    }

    /** Active search facets, filters and group-by chips rendered inside the template. */
    facetsHtml() {
      const search = this.search;
      const filters = search.spec.filters;
      let facets = "";
      if (search.text) facets += this.facetHtml("Search", search.text, 'data-action="clear-text"');
      for (const name of search.activeFilters) {
        const found = filters.find((f) => f.name === name);
        const label = found ? found.string : name;
        facets += this.facetHtml(label, label,
          'data-action="filter" data-filter="' + escapeHtml(name) + '"');
      }
      if (search.groupby)
        facets += this.facetHtml("Group By", this.groupByLabel(search.groupby),
          'data-action="clear-group-by"');
      if (search.groupby2)
        facets += this.facetHtml("Then By", this.groupByLabel(search.groupby2),
          'data-action="clear-group-by"');
      return runtime.markSafe(facets);
    }

    filterItemsHtml() {
      const search = this.search;
      const active = search.activeFilters;
      let previousSeparator = "";
      return runtime.markSafe(search.spec.filters.map((f) => {
        const divider = previousSeparator && previousSeparator !== f.separator
          ? '<div class="o_dropdown_divider"></div>' : "";
        previousSeparator = f.separator;
        return divider + '<button type="button" class="chip'
          + (active.includes(f.name) ? " active" : "") + '"'
          + ' data-action="filter" data-filter="' + escapeHtml(f.name) + '">'
          + escapeHtml(f.string) + "</button>";
      }).join(""));
    }

    groupItemsHtml(second) {
      const search = this.search;
      const current = second ? search.groupby2 : search.groupby;
      return runtime.markSafe(search.spec.groupbys.map((g) =>
        '<button type="button" class="chip' + (current === g.name ? " active" : "") + '"'
        + ' data-action="' + (second ? "group-by2" : "group-by")
        + '" data-value="' + escapeHtml(g.name) + '">'
        + escapeHtml(g.string) + "</button>").join(""));
    }

    favoritesHtml() {
      const search = this.search;
      const favorites = search.favorites.map((f) =>
        '<div class="o_favorite_entry' + (search.activeFavorite === f.id ? " active" : "") + '">'
        + '<button type="button" class="chip' + (search.activeFavorite === f.id ? " active" : "") + '"'
        + ' data-action="favorite" data-favorite="' + escapeHtml(f.id) + '">'
        + escapeHtml(f.name) + "</button>"
        + (f.arch ? "" : '<button type="button" class="o_favorite_remove"'
          + ' data-action="favorite-remove" data-favorite="' + escapeHtml(f.id) + '"'
          + ' aria-label="Remove ' + escapeHtml(f.name) + '">\u00d7</button>')
        + "</div>").join("");
      return runtime.markSafe(favorites || '<div class="o_favorite_empty">No favorites yet</div>');
    }

    aggregateOptionsHtml() {
      const search = this.search;
      return runtime.markSafe(this.aggregateOptions().map((o) =>
        '<option value="' + escapeHtml(o.value) + '"' + (search.aggregate === o.value ? " selected" : "")
        + ">" + escapeHtml(o.label) + "</option>").join(""));
    }

    pageSizeOptionsHtml() {
      const search = this.search;
      return runtime.markSafe([20, 50, 100].map((n) =>
        '<option value="' + n + '"' + (search.limit === n ? " selected" : "") + ">"
        + n + "</option>").join(""));
    }

    hasClear() {
      const search = this.search;
      return Boolean(search.activeFilters.length || search.text || search.groupby);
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
