(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Ordered registry of cog menu items; addons contribute through sequence. */
  runtime.cogRegistry = new runtime.RuntimeRegistry("cog action", "cog_actions");

  /** Odoo action menu (cog): built-in record actions plus registered extensions. */
  class Cog extends runtime.Component {
    static get viewType() { return "cog"; }

    constructor(props, env) {
      super(props, env);
      this.open = false;
    }

    context() {
      const store = this.props.store;
      const search = this.props.search;
      const getIds = this.props.getSelectedIds;
      const ids = typeof getIds === "function"
        ? (getIds() || []).map(Number).filter((id) => Number.isSafeInteger(id)) : [];
      return {
        model: this.props.model || (store && typeof store.get === "function" ? store.get("model") : "") || "",
        ids: ids,
        records: ids,
        store: store,
        search: search,
        dataset: this.props.dataset || null,
        env: this.env
      };
    }

    /** Built-in Odoo cog items, in menu order, filtered by the active selection. */
    items(ctx) {
      const out = [
        { id: "new", string: "New", icon: "+", sequence: 10,
          visible: () => true,
          run: () => this.props.onNew && this.props.onNew() },
        { id: "duplicate", string: "Duplicate", icon: "\u29c9", sequence: 20,
          visible: (c) => c.ids.length === 1,
          run: (c) => this.datasetCall("copy", [c.ids[0]], "Duplicated") },
        { id: "delete", string: "Delete", icon: "\u00d7", sequence: 30,
          visible: (c) => c.ids.length > 0,
          run: (c) => this.datasetCall("unlink", c.ids, "Deleted " + c.ids.length + " record(s)") },
        { id: "export", string: "Export", icon: "\u2193", sequence: 40,
          visible: () => !!this.props.onExport,
          run: () => this.props.onExport && this.props.onExport() }
      ];
      for (const [id, spec] of runtime.cogRegistry.getEntries()) {
        if (!spec || typeof spec !== "object") continue;
        out.push({
          id: id,
          string: spec.label || spec.string || id,
          icon: spec.icon || "\u2022",
          cls: spec.cls || "",
          sequence: Number.isFinite(spec.sequence) ? spec.sequence : 50,
          visible: typeof spec.visible === "function" ? spec.visible : () => true,
          run: (c) => typeof spec.run === "function" ? spec.run(c) : undefined
        });
      }
      return out.filter((item) => item.visible(ctx))
        .sort((a, b) => a.sequence - b.sequence || a.id.localeCompare(b.id));
    }

    datasetCall(method, ids, message) {
      const ctx = this.context();
      if (!ctx.dataset || !ctx.model) {
        this.notify("Cog action requires a dataset", "warn");
        return Promise.resolve();
      }
      return ctx.dataset.callKw(ctx.model, method, [ids],
        { context: ctx.search && typeof ctx.search.context === "object" ? ctx.search.context : {} })
        .then(() => {
          this.notify(message, "ok");
          if (typeof this.props.onRefresh === "function") this.props.onRefresh();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    html() {
      const menu = this.items(this.context()).map((item) =>
        '<button type="button" class="o_menu_item' + (item.cls ? " " + escapeHtml(item.cls) : "") + '"'
        + ' data-action="cog-item" data-item="' + escapeHtml(item.id) + '">'
        + '<span class="o_menu_item_icon" aria-hidden="true">' + escapeHtml(item.icon) + "</span>"
        + '<span class="o_menu_item_label">' + escapeHtml(item.string) + "</span></button>").join("");
      return '<details class="o_dropdown o_cog"' + (this.open ? " open" : "") + '>'
        + '<summary class="o_cog_button" title="Action menu" aria-label="Action menu">\u2699</summary>'
        + '<div class="o_dropdown_menu o_action_menu">' + menu + "</div></details>";
    }

    closeDropdown(target) {
      const menu = target && target.closest ? target.closest("details.o_dropdown") : null;
      if (menu) menu.removeAttribute("open");
      this.open = false;
    }

    runItem(id) {
      const ctx = this.context();
      const item = this.items(ctx).find((entry) => entry.id === id);
      if (!item) {
        this.notify("unknown cog action: " + id, "warn");
        return Promise.resolve();
      }
      if (typeof this.props.onAction === "function") {
        const handled = this.props.onAction(id, ctx);
        if (handled !== undefined) return Promise.resolve(handled);
      }
      let result;
      try { result = item.run(ctx); }
      catch (e) { this.notify(e && e.message ? e.message : e, "error"); return Promise.resolve(); }
      if (result && typeof result.catch === "function")
        return result.catch((e) => this.notify(e && e.message ? e.message : e, "error"));
      return Promise.resolve(result);
    }

    onAction(action, event, target) {
      if (action !== "cog-item") return;
      this.closeDropdown(target);
      this.runItem(target.dataset.item);
    }
  }

  runtime.Cog = Cog;
})();
