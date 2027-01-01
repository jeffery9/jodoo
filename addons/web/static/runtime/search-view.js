import * as sdk from "../sdk/index.js";
import { ViewComponent } from "./view.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};

  /** JWC-SURF-002 canonical favoriteMenu extension entries. */
  const favoriteMenu = sdk.registry.category("favoriteMenu");
  for (const entry of [
    { name: "favorite_save", label: "Save", sequence: 10,
      isDisplayed: (env) => !(env && env.readonly) },
    { name: "favorite_default", label: "Default?", sequence: 20,
      isDisplayed: (env) => Boolean(env && env.allowDefault) }
  ]) {
    if (!favoriteMenu.contains(entry.name)) favoriteMenu.add(entry.name, entry);
  }

  /** Control/search panel component backed by the canonical SearchModel semantic SDK. */
  class SearchView extends ViewComponent {
    static get viewType() { return "search"; }
    static get template() { return "web.SearchView"; }
    static get modelClass() { return sdk.SearchModel; }

    groupByLabel(name) {
      const found = this.search.spec.groupbys.find((g) => g.name === name);
      return found ? found.string : name;
    }

    /** Attributes alone do not reset a user-edited input value; sync on render. */
    afterRender() {
      const input = this.el && this.el.querySelector && this.el.querySelector("#search-input");
      if (input && input.value !== (this.search.text || ""))
        input.value = this.search.text || "";
    }

    /** Active search facets, filters and group-by chips rendered by the template. */
    facets() {
      return this.search.facetContribution();
    }

    filterItems() {
      const search = this.search;
      const active = search.activeFilters;
      let previousSeparator = "";
      return search.spec.filters.map((f) => {
        const divider = Boolean(previousSeparator && previousSeparator !== f.separator);
        previousSeparator = f.separator;
        return { divider: divider, name: f.name, label: f.string, active: active.includes(f.name) };
      });
    }

    groupItems(second) {
      const search = this.search;
      const current = second ? search.groupby2 : search.groupby;
      return search.spec.groupbys.map((g) => ({
        name: g.name, label: g.string, active: current === g.name,
        action: second ? "group-by2" : "group-by"
      }));
    }

    favorites() {
      const search = this.search;
      return search.favorites.map((f) => {
        const ir = search.irFilters.find((item) => item.id === f.id);
        const scope = ir ? ir.scope : "private";
        return {
          id: f.id, name: f.name, active: search.activeFavorite === f.id,
          removable: !f.arch, scope: scope, groupNumber: ir ? ir.groupNumber : 1
        };
      });
    }

    /** §10.4 search_favorite_scope: private (1) and shared (2) favorite groups. */
    favoriteGroups() {
      const all = this.favorites();
      return [
        { scope: "private", label: "Private",
          entries: all.filter((f) => f.scope === "private") },
        { scope: "shared", label: "Shared",
          entries: all.filter((f) => f.scope === "shared") }
      ].filter((group) => group.entries.length);
    }

    /** JWC-SURF-002 favoriteMenu entries in canonical sequence with isDisplayed(env). */
    favoriteMenuItems(env) {
      const ctx = env || this.env || {};
      return favoriteMenu.getAll().filter((entry) =>
        !entry || typeof entry.isDisplayed !== "function" || entry.isDisplayed(ctx));
    }

    /** §10.4 fifth search sub-function: comparison extension point via favoriteMenu/searchMenuTypes. */
    compareMenuItems(env) {
      const ctx = env || this.env || this.props || {};
      const types = ctx.searchMenuTypes || (this.props && this.props.searchMenuTypes) || [];
      if (!Array.isArray(types) || (!types.includes("comparison") && !types.includes("compare")))
        return [];
      return this.favoriteMenuItems(ctx).filter((entry) => entry && entry.section === "compare");
    }

    pageSizeOptions() {
      const limit = this.search.limit;
      return [20, 50, 100].map((n) => ({ value: n, selected: limit === n }));
    }

    hasClear() {
      const search = this.search;
      return Boolean(search.activeFilters.length || search.text || search.groupby);
    }

    /** §10.4 search_facet_contribution: clearFilters removes only non-groupBy facets. */
    hasNonGroupByFacets() {
      const search = this.search;
      return Boolean(search.text || search.activeItems.some((i) => i.type !== "groupBy"));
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
        case "clear-filters":
          search.clearFilters();
          this.refreshActiveView();
          break;
        case "compare-menu": {
          const name = target && target.dataset ? target.dataset.value : "";
          const entry = this.compareMenuItems().find((item) => item.name === name);
          if (entry && typeof entry.handler === "function") entry.handler(this);
          else if (this.search && this.search.bus) this.search.bus.emit("search:compare", { name: name });
          else this.notify("Compare extension " + name + " has no handler", "warn");
          this.closeDropdown(target);
          break;
        }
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
export { SearchView };
