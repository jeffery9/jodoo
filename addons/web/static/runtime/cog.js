(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;

  /** Ordered registry of cog menu items; addons contribute through sequence. */
  runtime.cogRegistry = new runtime.RuntimeRegistry("cog action", "cog_actions");

  /** Odoo archive/unarchive semantics: each action applies only when the selection's active states agree. */
  function selectionActive(ctx, expected) {
    if (!Array.isArray(ctx.records) || ctx.records.length !== ctx.ids.length) return true;
    return ctx.records.every((r) => {
      const active = r ? r.active : undefined;
      const isActive = active === undefined || active === null
        ? true : (active === true || active === "true" || active === 1);
      return isActive === expected;
    });
  }

  /**
   * Odoo action menu (cog): two groups (Print, Actions), selection-aware
   * single/multi-record dispatch and context-bound actions from the backend.
   */
  class Cog extends runtime.Component {
    static get viewType() { return "cog"; }

    constructor(props, env) {
      super(props, env);
      this.open = false;
      this.model = props && props.model ? String(props.model) : "";
      this.boundActions = props && Array.isArray(props.boundActions) ? props.boundActions : [];
      this.boundReports = props && Array.isArray(props.boundReports) ? props.boundReports : [];
    }

    context() {
      const store = this.props.store;
      const search = this.props.search;
      const getIds = this.props.getSelectedIds;
      const ids = typeof getIds === "function"
        ? (getIds() || []).map(Number).filter((id) => Number.isSafeInteger(id)) : [];
      const records = store && typeof store.get === "function"
        ? (store.get("records") || []) : [];
      const selected = records.filter((r) => r && ids.includes(Number(r.id)));
      const fields = (this.props.fields || (store && typeof store.get === "function"
        ? store.get("fields") : null) || {});
      return {
        model: this.props.model || (store && typeof store.get === "function" ? store.get("model") : "") || "",
        ids: ids,
        activeIds: ids,
        activeId: ids.length === 1 ? ids[0] : null,
        count: ids.length,
        records: selected,
        store: store,
        fields: fields,
        hasActive: !!fields.active,
        search: search,
        dataset: this.props.dataset || null,
        client: this.props.client || null,
        env: this.env
      };
    }

    /** Loads model-bound actions (binding_type=action / report) from the backend. */
    setModel(model) {
      const next = String(model || "");
      if (next === this.model) return Promise.resolve();
      this.model = next;
      this.boundActions = [];
      this.boundReports = [];
      const client = this.props.client;
      if (!next || !client || typeof client.request !== "function") return Promise.resolve();
      return Promise.all([
        client.request("/web/action/bindings", { model: next, binding_type: "action" })
          .then((data) => { this.boundActions = (data && data.actions) || []; })
          .catch(() => { this.boundActions = []; }),
        client.request("/web/action/bindings", { model: next, binding_type: "report" })
          .then((data) => { this.boundReports = (data && data.actions) || []; })
          .catch(() => { this.boundReports = []; })
      ]).then(() => {
        if (this.model === next) this.render();
      });
    }

    /** Built-in Odoo cog items split into Print and Actions groups. */
    items(ctx) {
      const out = [
        { id: "print", string: "Print PDF", group: "print", icon: "\u2399", sequence: 10,
          visible: (c) => !!c.model && c.ids.length > 0,
          run: (c) => typeof this.props.onPrint === "function"
            ? this.props.onPrint(c) : this.notify("No print handler configured", "warn") },
        { id: "duplicate", string: "Duplicate", group: "actions", icon: "\u29c9", sequence: 20,
          visible: (c) => c.ids.length === 1,
          run: (c) => this.call("copy", [c.ids[0]], undefined, "Duplicated") },
        { id: "export", string: "Export", group: "actions", icon: "\u2193", sequence: 30,
          visible: (c) => c.ids.length > 0 && !!this.props.onExport,
          run: (c) => this.props.onExport && this.props.onExport(c) },
        { id: "unlink", string: "Delete", group: "actions", icon: "\u00d7", sequence: 40,
          visible: (c) => c.ids.length > 0,
          run: (c) => this.call("unlink", c.ids, undefined,
            "Deleted " + c.ids.length + " record(s)") },
        { id: "archive", string: "Archive", group: "actions", icon: "\u2612", sequence: 50,
          visible: (c) => c.ids.length > 0 && c.hasActive && selectionActive(c, true),
          run: (c) => this.call("write", c.ids, { active: false },
            "Archived " + c.ids.length + " record(s)") },
        { id: "unarchive", string: "Unarchive", group: "actions", icon: "\u2611", sequence: 60,
          visible: (c) => c.ids.length > 0 && c.hasActive && selectionActive(c, false),
          run: (c) => this.call("write", c.ids, { active: true },
            "Unarchived " + c.ids.length + " record(s)") }
      ];
      for (const report of this.boundReports) {
        if (!report || report.id == null) continue;
        out.push({
          id: "report:" + report.id,
          string: report.name || report.report_name || ("Report " + report.id),
          group: "print", icon: "\u2399", sequence: 15,
          visible: (c) => c.ids.length > 0 && (!report.model || report.model === c.model),
          run: (c) => typeof this.props.onPrint === "function"
            ? this.props.onPrint(c, report)
            : this.notify("No print handler configured", "warn")
        });
      }
      for (const [id, spec] of runtime.cogRegistry.getEntries()) {
        if (!spec || typeof spec !== "object") continue;
        const group = spec.group || (Array.isArray(spec.groups) ? spec.groups[0] : null) || "actions";
        const multi = spec.multi !== false;
        out.push({
          id: id,
          string: spec.label || spec.string || id,
          icon: spec.icon || "\u2022",
          cls: spec.cls || "",
          group: group,
          sequence: Number.isFinite(spec.sequence) ? spec.sequence : 70,
          visible: (c) => (spec.contextAction === true || c.ids.length > 0)
            && (multi || c.ids.length === 1)
            && (typeof spec.visible === "function" ? spec.visible(c) : true),
          run: (c) => typeof spec.run === "function" ? spec.run(c) : undefined
        });
      }
      // Model-bound context actions may resolve their own domain without a selection.
      for (const action of this.boundActions) {
        if (!action || action.id == null) continue;
        const key = "bound:" + (action.type || "ir.actions.server") + ":" + action.id;
        out.push({
          id: key,
          string: action.name || ("Action " + action.id),
          group: "actions", icon: action.icon || "\u2022", sequence: 80,
          visible: (c) => !!c.model && (!action.model_name || action.model_name === c.model),
          run: (c) => this.runBoundAction(action, c)
        });
      }
      return out.filter((item) => item.visible(ctx))
        .sort((a, b) => a.sequence - b.sequence || a.id.localeCompare(b.id));
    }

    /** Two Odoo cog groups: Print (PDF) and Actions (record + context actions). */
    groups(ctx) {
      const items = this.items(ctx);
      return [
        { id: "print", label: "Print", items: items.filter((i) => i.group === "print") },
        { id: "actions", label: "Actions", items: items.filter((i) => i.group !== "print") }
      ];
    }

    call(method, ids, payload, message) {
      const ctx = this.context();
      if (!ctx.dataset || !ctx.model) {
        this.notify("Cog action requires a dataset", "warn");
        return Promise.resolve();
      }
      const args = payload === undefined ? [ids] : [ids, payload];
      return ctx.dataset.callKw(ctx.model, method, args, {
        context: ctx.search && typeof ctx.search.context === "object" ? ctx.search.context : {}
      }).then(() => {
        this.notify(message, "ok");
        if (typeof this.props.onRefresh === "function") this.props.onRefresh();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    /** Executes a model-bound action with Odoo's active_model / active_ids context. */
    runBoundAction(action, ctx) {
      if (typeof this.props.onBoundAction === "function")
        return this.props.onBoundAction(action, ctx);
      if (!ctx.client) {
        this.notify("Bound action requires a client", "warn");
        return Promise.resolve();
      }
      const model = action.type || "ir.actions.server";
      const base = ctx.search && typeof ctx.search.context === "object" ? ctx.search.context : {};
      return ctx.client.request("/web/action/run", Object.assign({}, base, {
        action_id: action.id,
        active_model: ctx.model,
        active_ids: ctx.ids,
        active_id: ctx.activeId
      }), "POST").then(() => {
        this.notify((action.name || "Action") + " executed for " + ctx.ids.length + " record(s)", "ok");
        if (typeof this.props.onRefresh === "function") this.props.onRefresh();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    html() {
      const ctx = this.context();
      const menu = this.groups(ctx).map((group) =>
        '<div class="o_cog_group" data-group="' + escapeHtml(group.id) + '">'
        + '<div class="o_cog_group_label">' + escapeHtml(group.label) + "</div>"
        + (group.items.map((item) =>
          '<button type="button" class="o_menu_item' + (item.cls ? " " + escapeHtml(item.cls) : "") + '"'
          + ' data-action="cog-item" data-item="' + escapeHtml(item.id) + '"'
          + ' data-group="' + escapeHtml(item.group) + '">'
          + '<span class="o_menu_item_icon" aria-hidden="true">'
          + runtime.iconHtml(item.icon, escapeHtml(item.icon)) + "</span>"
          + '<span class="o_menu_item_label">' + escapeHtml(item.string) + "</span></button>").join("")
          || '<div class="o_cog_empty">No actions</div>')
        + "</div>").join('<div class="o_dropdown_divider"></div>');
      return '<details class="o_dropdown o_cog"' + (this.open ? " open" : "") + '>'
        + '<summary class="o_cog_button" title="Action menu" aria-label="Action menu">\u2699'
        + (ctx.count > 1 ? '<span class="o_cog_selection_count">' + ctx.count + "</span>" : "")
        + "</summary>"
        + '<div class="o_dropdown_menu o_action_menu">' + menu + "</div></details>";
    }

    closeDropdown(target) {
      const menu = target && target.closest ? target.closest("details.o_dropdown") : null;
      if (menu) menu.removeAttribute("open");
      this.open = false;
    }

    runItem(id) {
      const ctx = this.context();
      const item = this.items(ctx).find((entry) => entry.id === id
        || entry.id === "unlink" && id === "delete");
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
