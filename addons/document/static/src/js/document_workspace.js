(function () {
  "use strict";

  const runtime = window.jodooRuntime;
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  const MODEL = "document.document";
  const UNIT_MODEL = "hr.org.unit";
  const RECENT_FIELDS = ["name", "doc_number", "workflow_state", "doc_type", "security_level",
    "urgency", "version_no", "published_on"];
  const COMPOSER_SELECTS = ["security_level", "urgency", "access_scope"];

  /**
   * js_class kanban renderer for document.document.
   *
   * Columns, labels and buttons stay owned by the server arch and field
   * metadata; this renderer only adds compact workflow badges to each card.
   */
  class DocumentWorkflowBoard extends runtime.KanbanView {
    static get viewType() { return "kanban"; }

    cardDecoration(record) {
      const badges = [];
      for (const name of ["doc_number", "doc_type", "security_level", "urgency",
        "version_no", "published_on"]) {
        const meta = this.fields[name];
        const value = record[name];
        if (!meta || value == null || value === "") continue;
        badges.push('<span class="o_document_badge o_document_' + escapeHtml(name) + '">'
          + escapeHtml(this.formatValue(name, value)) + "</span>");
      }
      return badges.length
        ? '<div class="o_document_badges">' + badges.join("") + "</div>" : "";
    }
  }

  const kanban = runtime.resolveViewDescription("kanban");
  sdk.registry.category("views").add("document_workflow_board", {
    type: "kanban",
    Controller: DocumentWorkflowBoard,
    props: kanban ? kanban.props : undefined
  }, { force: true });

  /** Leaf child components mounted into document.Workspace [data-slot] hosts. */
  class DocumentTiles extends runtime.Component {
    static get template() { return "document.Tiles"; }
    get workspace() { return (this.props && this.props.workspace) || null; }
    columns() { return this.workspace ? this.workspace.workflowColumns() : []; }
  }

  class DocumentComposer extends runtime.Component {
    static get template() { return "document.Composer"; }
    get workspace() { return (this.props && this.props.workspace) || null; }
    selectFields() {
      const workspace = this.workspace;
      return COMPOSER_SELECTS.map((name) => {
        const meta = workspace.fieldMeta(name);
        const selected = meta.default != null ? String(meta.default) : "";
        return { name: name, label: workspace.fieldLabel(name),
          options: workspace.selectionOptions(name).map((option) => ({
            key: option.key, label: option.label,
            selected: String(option.key) === selected })) };
      });
    }
    unitOptions() {
      return ((this.workspace && this.workspace.state.units) || []).map((unit) =>
        ({ key: String(unit.id),
          label: String(unit.name != null ? unit.name : "#" + unit.id) }));
    }
  }

  class DocumentRecent extends runtime.Component {
    static get template() { return "document.Recent"; }
    get workspace() { return (this.props && this.props.workspace) || null; }
    recordEntries() {
      const workspace = this.workspace;
      return ((workspace && workspace.state.records) || []).map((record) => {
        const badges = [];
        for (const name of ["workflow_state", "doc_type", "security_level", "urgency"]) {
          const text = workspace.formatValue(name, record[name]);
          if (text) badges.push({ name: name, label: text });
        }
        const metaParts = [];
        if (record.doc_number != null && record.doc_number !== "")
          metaParts.push(workspace.fieldLabel("doc_number") + ": " + record.doc_number);
        if (record.version_no != null && record.version_no !== "")
          metaParts.push(workspace.fieldLabel("version_no") + ": " + record.version_no);
        if (record.published_on != null && record.published_on !== "")
          metaParts.push(workspace.fieldLabel("published_on") + ": " + record.published_on);
        return { id: String(Number(record.id)),
          title: record.name != null && record.name !== ""
            ? String(record.name) : "#" + record.id,
          badges: badges, meta: metaParts.join(" \u00b7 ") };
      });
    }
  }

  /**
   * Client action for the document workspace: workflow overview tiles,
   * recent documents and an official-draft composer delegating to the
   * document.document draft model method.
   */
  class DocumentWorkspace extends runtime.Component {
    static get viewType() { return "document-workspace"; }
    static get template() { return "document.Workspace"; }

    constructor(props, env) {
      super(props, env);
      this.jodoo = (props && props.jodoo) || window.jodoo || null;
      this.state = {
        loading: true,
        error: "",
        fields: {},
        groups: [],
        records: [],
        units: [],
        composing: false,
        submitting: false,
        submitError: ""
      };
      this._loadSeq = 0;
      this.add(new DocumentTiles({ workspace: this }, env), "tiles");
      this.add(new DocumentComposer({ workspace: this }, env), "composer");
      this.add(new DocumentRecent({ workspace: this }, env), "recent");
    }

    renderNow() {
      const result = super.renderNow();
      for (const entry of this.children) if (entry.child.mounted) entry.child.renderNow();
      return result;
    }

    onMounted() { this.load(); }

    get dataset() {
      return this.jodoo && this.jodoo.dataset ? this.jodoo.dataset : null;
    }

    get names() {
      return this.jodoo && this.jodoo.names ? this.jodoo.names : null;
    }

    notify(message, level) {
      if (this.jodoo && typeof this.jodoo.notify === "function")
        this.jodoo.notify(message, level || "info");
    }

    load() {
      const dataset = this.dataset;
      if (!dataset) {
        this.setState({ loading: false, error: "Dataset is unavailable" });
        return Promise.resolve();
      }
      const seq = ++this._loadSeq;
      this.setState({ loading: true, error: "" });
      const listPromise = Promise.resolve()
        .then(() => dataset.searchRead(MODEL, [], RECENT_FIELDS, "id desc", 40, 0))
        .catch(() => null);
      const groupPromise = typeof dataset.readGroup === "function"
        ? Promise.resolve()
          .then(() => dataset.readGroup(MODEL, ["workflow_state"], [], ["__count"]))
          .catch(() => null)
        : Promise.resolve(null);
      const metaPromise = typeof dataset.loadViews === "function"
        ? Promise.resolve()
          .then(() => dataset.loadViews(MODEL, ["list"]))
          .catch(() => null)
        : Promise.resolve(null);
      const unitPromise = Promise.resolve()
        .then(() => dataset.searchRead(UNIT_MODEL, [], ["name"], "id asc", 100, 0))
        .catch(() => null);
      return Promise.all([listPromise, groupPromise, metaPromise, unitPromise])
        .then(([listData, groupData, metaData, unitData]) => {
          if (seq !== this._loadSeq) return null;
          const fields = (metaData && metaData.fields) || {};
          const records = (listData && listData.records) || [];
          const groups = (groupData && groupData.groups) || [];
          const units = (unitData && unitData.records) || [];
          return this.loadDisplayNames(records, fields).then(() => {
            if (seq !== this._loadSeq) return null;
            this.setState({ loading: false, error: "", fields: fields,
              records: records, groups: groups, units: units });
            return null;
          });
        })
        .catch((error) => {
          if (seq !== this._loadSeq) return null;
          this.setState({ loading: false, error: error && error.message
            ? error.message : String(error) });
          return null;
        });
    }

    loadDisplayNames(records, fields) {
      const names = this.names;
      if (!names || typeof names.load !== "function" || !records.length)
        return Promise.resolve();
      const buckets = new Map();
      for (const [name, meta] of Object.entries(fields || {})) {
        if (!meta || meta.type !== "many2one" || !meta.comodel) continue;
        const ids = buckets.get(meta.comodel) || [];
        for (const record of records) {
          const id = Number(record[name]);
          if (Number.isSafeInteger(id) && id > 0) ids.push(id);
        }
        if (ids.length) buckets.set(meta.comodel, ids);
      }
      const jobs = [];
      for (const [model, ids] of buckets) {
        jobs.push(Promise.resolve().then(() => names.load(model, ids)).catch(() => null));
      }
      return Promise.all(jobs);
    }

    fieldMeta(name) {
      return (this.state.fields && this.state.fields[name]) || {};
    }

    fieldLabel(name) {
      const meta = this.fieldMeta(name);
      return meta.string ? String(meta.string) : name;
    }

    formatValue(name, value) {
      if (value == null || value === "") return "";
      const meta = this.fieldMeta(name);
      const names = this.names;
      if (names && typeof names.format === "function")
        return names.format(MODEL, value, meta);
      if (meta.type === "selection" && Array.isArray(meta.selection)) {
        for (const option of meta.selection) {
          if (Array.isArray(option) && String(option[0]) === String(value))
            return String(option[1] == null ? option[0] : option[1]);
          if (!Array.isArray(option) && String(option) === String(value))
            return String(option);
        }
      }
      return String(value);
    }

    selectionOptions(name) {
      const meta = this.fieldMeta(name);
      const out = [];
      if (!meta || !Array.isArray(meta.selection)) return out;
      for (const option of meta.selection) {
        if (Array.isArray(option)) {
          out.push({ key: String(option[0]),
            label: String(option[1] == null ? option[0] : option[1]) });
        } else {
          out.push({ key: String(option), label: String(option) });
        }
      }
      return out;
    }

    workflowColumns() {
      const declared = this.selectionOptions("workflow_state");
      const counts = new Map();
      for (const group of this.state.groups || []) {
        const key = group && group.workflow_state != null ? String(group.workflow_state) : "";
        const count = Number(group && group.__count);
        counts.set(key, (counts.get(key) || 0) + (Number.isFinite(count) ? count : 0));
      }
      if (declared.length) {
        return declared.map((option) => ({
          key: option.key,
          label: option.label,
          count: counts.get(option.key) || 0
        }));
      }
      const out = [];
      for (const [key, count] of counts) {
        out.push({ key: key, label: this.formatValue("workflow_state", key), count: count });
      }
      return out;
    }

    openState(state) {
      if (state == null || state === "" || !this.jodoo) return;
      const ui = this.jodoo.ui;
      if (ui && typeof ui.openView === "function") {
        ui.openView(MODEL, "kanban,list,form,search",
          [["workflow_state", "=", String(state)]]);
      }
    }

    readValue(name) {
      if (!this.el || typeof this.el.querySelector !== "function") return "";
      const input = this.el.querySelector('[name="' + name + '"]');
      return input && input.value != null ? String(input.value) : "";
    }

    submitDraft() {
      if (this.state.submitting) return;
      const dataset = this.dataset;
      if (!dataset) {
        this.setState({ submitError: "Dataset is unavailable" });
        return;
      }
      const name = this.readValue("name").trim();
      if (!name) {
        this.setState({ submitError: "Document name is required" });
        this.notify("Document name is required", "warn");
        return;
      }
      const vals = { name: name };
      const docNumber = this.readValue("doc_number").trim();
      if (docNumber) vals.doc_number = docNumber;
      const description = this.readValue("description").trim();
      if (description) vals.description = description;
      for (const field of COMPOSER_SELECTS) {
        const value = this.readValue(field);
        if (value) vals[field] = value;
      }
      const unitId = Number(this.readValue("author_unit_id"));
      if (Number.isSafeInteger(unitId) && unitId > 0) vals.author_unit_id = unitId;
      this.setState({ submitting: true, submitError: "" });
      Promise.resolve()
        .then(() => dataset.callKw(MODEL, "draft", [vals, null, null], {}))
        .then((result) => {
          const id = Number(result);
          this.setState({ submitting: false, composing: false, submitError: "" });
          this.notify("Official document draft created", "ok");
          if (this.jodoo && typeof this.jodoo.openForm === "function"
            && Number.isSafeInteger(id) && id > 0) {
            this.jodoo.openForm(MODEL, id);
          } else {
            this.load();
          }
        })
        .catch((error) => {
          const message = error && error.message ? error.message : String(error);
          this.setState({ submitting: false, submitError: message });
          this.notify(message, "error");
        });
    }

    onAction(action, event, target) {
      if (action === "refresh") {
        this.load();
      } else if (action === "open-state") {
        this.openState(target.dataset.state);
      } else if (action === "open-document") {
        const id = Number(target.dataset.id);
        if (Number.isSafeInteger(id) && id > 0 && this.jodoo
          && typeof this.jodoo.openForm === "function") {
          this.jodoo.openForm(MODEL, id);
        }
      } else if (action === "toggle-compose") {
        this.setState({ composing: !this.state.composing, submitError: "" });
      } else if (action === "submit-draft") {
        this.submitDraft();
      }
    }
  }

  const workspaceComponent = {
    mount(container, payload, jodoo) {
      const component = new DocumentWorkspace(
        { jodoo: jodoo || window.jodoo || null, payload: payload || {} }, null);
      component.mount(container);
      return component;
    }
  };
  if (window.jodooComponents && typeof window.jodooComponents.register === "function")
    window.jodooComponents.register("document.workspace", workspaceComponent);

  runtime.DocumentWorkspace = DocumentWorkspace;
  runtime.DocumentWorkflowBoard = DocumentWorkflowBoard;
})();
