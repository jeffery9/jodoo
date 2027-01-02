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

    groupItems() {
      const search = this.search;
      return search.spec.groupbys.map((g) => ({
        name: g.name, label: g.string, active: search.groupby === g.name,
        action: "group-by"
      }));
    }

    /** Field metadata and operators shared by the custom filter/group-by dialogs. */
    customFieldChoices() {
      return this.search.customFieldChoices();
    }

    customFilterOperators(meta) {
      const type = meta && meta.type;
      if (type === "boolean") return ["=", "!="];
      if (["integer", "float", "monetary", "date", "datetime"].includes(type))
        return ["=", "!=", "<", ">", "<=", ">=", "in", "not in"];
      if (["selection", "many2one", "many2one_reference"].includes(type))
        return ["=", "!=", "in", "not in"];
      return ["ilike", "not ilike", "=", "!=", "in", "not in"];
    }

    customFilterOperatorLabel(operator) {
      return operator === "ilike" ? "contains"
        : (operator === "not ilike" ? "does not contain" : operator);
    }

    _dialogHost() {
      const doc = this.el && this.el.ownerDocument;
      return doc ? doc.getElementById("modal") : null;
    }

    _closeCustomDialog() {
      const host = this._dialogHost();
      if (!host) return;
      host.hidden = true;
      runtime.dom.replace(host, []);
    }

    _openCustomDialog(title, rows) {
      const host = this._dialogHost();
      if (!host) return null;
      if (this.el && this.el.querySelectorAll)
        for (const menu of this.el.querySelectorAll("details.o_dropdown[open]"))
          menu.removeAttribute("open");
      const close = () => this._closeCustomDialog();
      const panel = runtime.dom.create("div", { class: "panel" }, [
        runtime.dom.create("div", { class: "o_dialog_header" }, [
          runtime.dom.create("h3", { text: title }),
          runtime.dom.create("button", { type: "button", class: "o_dialog_close",
            "data-action": "custom-dialog-close", "aria-label": "Close", text: "\u00d7" })
        ]),
        runtime.dom.create("div", { class: "o_dialog_body" }, rows),
        runtime.dom.create("div", { class: "actions" }, [
          runtime.dom.create("button", { type: "button",
            "data-action": "custom-dialog-close", text: "Cancel" })
        ])
      ]);
      runtime.dom.replace(host, [panel]);
      host.hidden = false;
      for (const btn of host.querySelectorAll('[data-action="custom-dialog-close"]'))
        btn.addEventListener("click", close);
      host.addEventListener("keydown", (event) => {
        if (event.key === "Escape") {
          event.preventDefault();
          close();
        } else if (event.key === "Enter" && event.target && event.target.tagName === "INPUT") {
          const apply = host.querySelector(".actions .btn-primary");
          if (apply) {
            event.preventDefault();
            apply.click();
          }
        }
      });
      return host;
    }

    openCustomFilterDialog() {
      const choices = this.customFieldChoices();
      if (!choices.length) {
        this.notify("No fields available for a custom filter", "warn");
        return;
      }
      const fieldSelect = runtime.dom.create("select", { name: "field", "aria-label": "Field" },
        choices.map((f) => runtime.dom.create("option", { value: f.name, text: f.label })));
      const operatorSelect = runtime.dom.create("select", { name: "operator", "aria-label": "Operator" });
      const valueHost = runtime.dom.create("span", { class: "o_custom_filter_value_host" });
      let valueControl = null;
      const syncValueControl = () => {
        const meta = choices.find((f) => f.name === fieldSelect.value);
        const listOp = operatorSelect.value === "in" || operatorSelect.value === "not in";
        let options = null;
        if (!listOp && meta && meta.type === "boolean")
          options = [["", "Select a value"], ["true", "True"], ["false", "False"]];
        else if (!listOp && meta && meta.type === "selection" && Array.isArray(meta.selection))
          options = [["", "Select a value"]].concat(meta.selection.map((s) => Array.isArray(s)
            ? [String(s[0]), String(s[1] || s[0])]
            : [String(s && s.value), String((s && s.label) || (s && s.value))]));
        valueControl = options
          ? runtime.dom.create("select", { name: "value", "aria-label": "Value" },
            options.map(([value, text]) => runtime.dom.create("option", { value: value, text: text })))
          : runtime.dom.create("input", { type: "text", name: "value",
            "aria-label": "Value", placeholder: "Value" });
        runtime.dom.replace(valueHost, [valueControl]);
      };
      const syncOperators = () => {
        const meta = choices.find((f) => f.name === fieldSelect.value);
        runtime.dom.replace(operatorSelect, this.customFilterOperators(meta).map((op) =>
          runtime.dom.create("option", { value: op, text: this.customFilterOperatorLabel(op) })));
        syncValueControl();
      };
      const host = this._openCustomDialog("Add custom filter", [
        runtime.dom.create("label", { class: "o_custom_filter_row" }, [
          runtime.dom.text("Field"), fieldSelect
        ]),
        runtime.dom.create("label", { class: "o_custom_filter_row" }, [
          runtime.dom.text("Operator"), operatorSelect
        ]),
        runtime.dom.create("label", { class: "o_custom_filter_row" }, [
          runtime.dom.text("Value"), valueHost
        ])
      ]);
      if (!host) return;
      syncOperators();
      fieldSelect.addEventListener("change", syncOperators);
      operatorSelect.addEventListener("change", syncValueControl);
      const apply = runtime.dom.create("button", { type: "button", class: "btn-primary",
        "data-action": "custom-filter-apply", text: "Add" });
      const actions = host.querySelector(".actions");
      if (actions) actions.appendChild(apply);
      apply.addEventListener("click", () => {
        const added = this.search.addCustomFilter({
          field: fieldSelect.value, operator: operatorSelect.value, value: valueControl.value
        });
        if (!added) {
          this.notify("Invalid custom filter value", "warn");
          return;
        }
        this._closeCustomDialog();
        this.refreshActiveView();
      });
    }

    openCustomGroupByDialog() {
      const choices = this.customFieldChoices();
      if (!choices.length) {
        this.notify("No fields available for a custom group by", "warn");
        return;
      }
      const fieldSelect = runtime.dom.create("select", { name: "groupby", "aria-label": "Group by field" },
        choices.map((f) => runtime.dom.create("option", { value: f.name, text: f.label })));
      const host = this._openCustomDialog("Add custom group by", [
        runtime.dom.create("label", { class: "o_custom_filter_row" }, [
          runtime.dom.text("Field"), fieldSelect
        ])
      ]);
      if (!host) return;
      const apply = runtime.dom.create("button", { type: "button", class: "btn-primary",
        "data-action": "custom-groupby-apply", text: "Apply" });
      const actions = host.querySelector(".actions");
      if (actions) actions.appendChild(apply);
      apply.addEventListener("click", () => {
        if (!this.search.addCustomGroupBy(fieldSelect.value)) {
          this.notify("Invalid custom group by field", "warn");
          return;
        }
        this._closeCustomDialog();
        this.refreshActiveView();
      });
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
      return Boolean(search.activeFilters.length || search.text || search.groupby
        || Object.keys(search.customFilters).length || search._baseExtraDomain.length);
    }

    /** §10.4 search_facet_contribution: clearFilters removes only non-groupBy facets. */
    hasNonGroupByFacets() {
      const search = this.search;
      return Boolean(search.text || search._baseExtraDomain.length
        || search.activeItems.some((i) => i.type !== "groupBy"));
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
        case "remove-custom-filter":
          search.removeCustomFilter(target.dataset.filter);
          this.refreshActiveView();
          break;
        case "remove-extra-domain":
          search.removeExtraDomain();
          this.refreshActiveView();
          break;
        case "add-custom-filter":
          this.closeDropdown(target);
          this.openCustomFilterDialog();
          break;
        case "add-custom-group-by":
          this.closeDropdown(target);
          this.openCustomGroupByDialog();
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
