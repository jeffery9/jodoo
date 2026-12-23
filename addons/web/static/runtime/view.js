(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  /** Base class for Odoo view components with shared semantic helpers. */
  class ViewComponent extends runtime.Component {
    constructor(props, env) {
      super(props, env);
      this.viewType = this.constructor.viewType || (props && props.viewType) || "";
      this.renderToken = 0;
    }

    get model() { return this.props.model; }
    get store() { return this.props.store || this.props.state; }
    get gate() { return this.props.gate || null; }
    get fields() { return this.props.fields || {}; }
    get ir() { return this.props.ir || {}; }
    get search() { return this.props.search; }
    get names() { return this.props.names; }
    get client() { return this.props.client; }
    get dataset() { return this.props.dataset; }
    get sdk() { return sdk; }

    fieldLabel(name) {
      const meta = this.fields[name] || {};
      return meta.string || name;
    }
    visibleFieldNames() { return Object.keys(this.fields).filter((k) => k !== "id"); }
    irFieldNames(viewType) {
      const ir = this.props.irByType ? this.props.irByType[viewType || this.viewType] : this.ir;
      if (!ir) return null;
      const names = sdk.ArchCompiler.fields(ir).filter((n) => n !== "id" && this.fields[n]);
      return names.length ? Array.from(new Set(names)) : null;
    }
    modifierEnv(record) {
      return { uid: this.service("session").uid,
        active_id: record ? record.id : null, model: this.model };
    }
    activeDomain() { return sdk.Domain.toRPC(sdk.Domain.parse(this.props.domain || [])); }
    aggregateOptions() {
      const out = [{ value: "__count", label: "Count" }];
      for (const [name, meta] of Object.entries(this.fields))
        if (meta.type === "integer" || meta.type === "float")
          for (const op of ["sum", "avg"])
            out.push({ value: op + ":" + name, label: (meta.string || name) + " (" + op + ")" });
      return out;
    }
    aggregateSpec() {
      const a = this.search ? this.search.aggregate : "__count";
      const index = a.indexOf(":");
      return index < 0 ? [] : [a.slice(index + 1) + ":" + a.slice(0, index)];
    }
    aggregateValue(row) {
      const a = this.search ? this.search.aggregate : "__count";
      const index = a.indexOf(":");
      return index < 0 ? row.__count : row[a.slice(index + 1) + ":" + a.slice(0, index)];
    }
    visibleButtons(viewType, record) {
      const buttons = sdk.ArchCompiler.buttons(
        this.props.irByType ? this.props.irByType[viewType] : this.ir, viewType);
      return buttons.filter((b) => !b.modifiers
        || !sdk.Modifier.evaluate(b.modifiers, record || {}, this.modifierEnv(record || null)).invisible);
    }
    buttonHtml(btn, id) {
      const ids = id === undefined ? null : (id == null ? "[]" : "[" + Number(id) + "]");
      return '<button type="button" class="object-button ' + escapeHtml(btn.cls || "") + '"'
        + ' data-action="object-button" data-object-button="' + escapeHtml(btn.name) + '"'
        + (btn.type === "action" ? ' data-button-type="action"' : "")
        + (btn.action ? ' data-button-action="' + escapeHtml(btn.action) + '"' : "")
        + (ids === null ? "" : ' data-ids="' + escapeHtml(ids) + '"')
        + ">" + escapeHtml(btn.string) + "</button>";
    }
    selectedIds(container) {
      return Array.from(container.querySelectorAll("input[data-id]:checked"))
        .map((el) => Number(el.dataset.id));
    }
    invokeObjectButton(el, batchIds, closeModal) {
      const ids = el.hasAttribute("data-ids")
        ? JSON.parse(el.dataset.ids || "[]") : (batchIds || []);
      const name = el.dataset.objectButton;
      if (el.dataset.buttonType === "action") {
        const act = el.dataset.buttonAction;
        if (act && this.props.openAction) this.props.openAction(act, ids);
        else this.notify("Action button " + name + " has no action", "warn");
        return Promise.resolve();
      }
      return this.dataset.callKw(this.model, name, [ids],
        { context: this.search ? this.search.context : {} }).then(() => {
        if (closeModal) closeModal.hidden = true;
        this.notify(name + " executed", "ok");
        this.refreshActiveView();
      }).catch((err) => this.notify(err && err.message ? err.message : err, "error"));
    }
    bindObjectButtons(container, closeModal, batchIds) {
      container.querySelectorAll("button[data-object-button]").forEach((el) => {
        el.addEventListener("click", (e) => {
          e.stopPropagation();
          this.invokeObjectButton(el, batchIds, closeModal);
        });
      });
    }
    refreshActiveView() {
      if (typeof this.props.renderActiveView === "function") this.props.renderActiveView();
    }
    isCurrentToken(token) {
      if (token === undefined) return true;
      if (this.gate && typeof this.gate.isCurrent === "function")
        return this.gate.isCurrent("view", token) && token === this.renderToken;
      return token === this.renderToken;
    }

    refreshRecords(token) {
      const cols = this.irFieldNames(this.viewType) || this.visibleFieldNames().slice(0, 8);
      return this.dataset.searchRead(this.model, this.activeDomain(), cols,
        this.search ? this.search.order : "", this.search ? this.search.limit : 20,
        this.search ? this.search.offset : 0).then((data) => {
        if (!this.isCurrentToken(token)) return null;
        const store = this.store;
        const records = data.records || [];
        writeStore(store, { records: records, total: data.total || 0 });
        const relational = new Map();
        for (const [name, meta] of Object.entries(this.fields)) {
          if (meta.type !== "many2one" || !meta.comodel) continue;
          for (const row of records) {
            const id = Number(row[name]);
            if (!Number.isSafeInteger(id) || id <= 0) continue;
            if (!relational.has(meta.comodel)) relational.set(meta.comodel, []);
            relational.get(meta.comodel).push(id);
          }
        }
        const jobs = [];
        for (const [model, ids] of relational.entries())
          jobs.push(this.names.load(model, ids).catch(() => null));
        return Promise.all(jobs).then(() => this.isCurrentToken(token) ? data : null);
      });
    }
    formatValue(field, value) {
      return this.names.format(this.model, value, this.fields[field]);
    }
  }

  function writeStore(store, patch) {
    if (store && typeof store.patch === "function") return store.patch(patch);
    return Object.assign(store || {}, patch);
  }

  /** Builds and mounts view components from the semantic view registry. */
  class ViewBuilder {
    constructor(env, gate) {
      this.env = env;
      let serviceGate = null;
      if (env && typeof env.has === "function" && env.has("gate"))
        serviceGate = env.get("gate");
      this.gate = gate || serviceGate || null;
      this.currentView = null;
      this.token = 0;
    }
    register(type, ComponentClass, options) {
      runtime.viewRegistry.add(type, ComponentClass, options);
      return this;
    }
    available() { return runtime.viewRegistry.keys(); }
    isCurrent(token) {
      if (this.gate && typeof this.gate.isCurrent === "function")
        return token === this.token && this.gate.isCurrent("view", token);
      return token === this.token && this.currentView !== null;
    }
    nextToken() {
      this.token = this.gate && typeof this.gate.next === "function"
        ? this.gate.next("view") : this.token + 1;
      return this.token;
    }
    build(type, context) {
      const Ctor = runtime.viewRegistry.find(type);
      if (typeof Ctor !== "function") throw new Error("unknown view type: " + type);
      const props = Object.assign({}, context || {}, {
        env: this.env, viewType: type, builder: this, gate: this.gate
      });
      const incoming = props.state || {};
      props.store = props.store || (incoming instanceof runtime.ViewStore
        ? incoming
        : new runtime.ViewStore({
          records: incoming.records || [],
          total: incoming.total || 0,
          expandedGroups: incoming.expandedGroups || new Set(),
          calendarMonth: incoming.calendarMonth || null
        }));
      props.state = props.store.data || props.store;
      return new Ctor(props, this.env);
    }
    mount(type, context, container) {
      this.destroy();
      const token = this.nextToken();
      const instance = this.build(type, context);
      instance.renderToken = token;
      this.currentView = instance;
      instance.mount(container);
      return instance;
    }
    destroy() {
      if (this.currentView) {
        this.currentView.unmount();
        this.currentView = null;
      }
      this.nextToken();
    }
    current() { return this.currentView; }
  }

  runtime.ViewComponent = ViewComponent;
  runtime.ViewBuilder = ViewBuilder;
  runtime.writeStore = writeStore;
})();
