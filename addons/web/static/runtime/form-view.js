(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;
  const escapeHtml = runtime.escapeHtml;

  /** Form component: grouped arch layout, reactive modifiers, onchange and save. */
  class FormView extends runtime.ViewComponent {
    static get viewType() { return "form"; }

    constructor(props, env) {
      super(props, env);
      this.id = props.resId || null;
      this.record = null;
      this.layout = null;
      this.ready = false;
    }

    onMounted() {
      const fields = this.layoutFields();
      const before = this.id
        ? this.dataset.searchRead(this.model, [["id", "=", this.id]], fields, "", 1, 0)
            .then((d) => (d.records || [])[0] || {})
        : Promise.resolve(this.defaultValues(fields));
      before.then((row) => {
        this.record = new sdk.RecordProxy(this.model, row, this.client);
        this.layout = sdk.ArchCompiler.layout(this.props.irByType.form, "form");
        this.ready = true;
        this.render();
        this.bindReactivity();
        this.loadRelationalOptions();
        const modal = this.el.parentNode;
        this._keydown = (e) => {
          if ((e.ctrlKey || e.metaKey) && e.key === "s") {
            e.preventDefault();
            this.save();
          } else if (e.key === "Escape") this.close();
        };
        if (modal) modal.addEventListener("keydown", this._keydown);
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    onWillUnmount() {
      const modal = this.el && this.el.parentNode;
      if (modal && this._keydown) modal.removeEventListener("keydown", this._keydown);
      this._keydown = null;
    }

    layoutFields() {
      const layout = sdk.ArchCompiler.layout(this.props.irByType.form, "form");
      const names = layout.fields.length ? layout.fields.map((f) => f.name) : this.visibleFieldNames();
      return names;
    }

    defaultValues(fields) {
      const row = Object.create(null);
      for (const name of fields) {
        const meta = this.fields[name] || {};
        if (meta.default !== undefined && meta.default !== null) row[name] = meta.default;
      }
      return row;
    }

    html() {
      if (!this.ready) return '<div class="panel"><div class="skeleton"><div class="skeleton-line"></div></div></div>';
      const form = this.layout.groups.map((group) =>
        '<div class="form-group">' + (group.label
          ? '<h4 class="group-label">' + escapeHtml(group.label) + "</h4>" : "")
        + group.fields.map((spec) => this.fieldHtml(spec)).join("") + "</div>").join("");
      return '<div class="panel"><h3>' + (this.id ? "Edit " : "New ")
        + escapeHtml(this.model) + "</h3>" + form + '<div class="actions">' +
        (this.id ? '<button type="button" data-action="delete">Delete</button>' : "") +
        '<button type="button" data-action="cancel">Cancel</button>' +
        '<button type="button" class="primary" data-action="save">Save</button></div></div>';
    }

    fieldHtml(spec) {
      const meta = this.fields[spec.name] || {};
      const mods = sdk.Modifier.evaluate(spec.modifiers, this.record, this.modifierEnv(this.record));
      const readonly = mods.readonly || spec.readonly || (meta.readonly && !this.id);
      const required = mods.required || spec.required;
      const invisible = mods.invisible || spec.invisible;
      return '<div class="field' + (invisible ? " is-hidden" : "") + '" data-field-wrap="'
        + escapeHtml(spec.name) + '"><label>' + escapeHtml(spec.string || this.fieldLabel(spec.name))
        + (required ? " *" : "") + "</label>"
        + runtime.widgets.html(spec.name, meta, this.record.get(spec.name), readonly, required,
          { placeholder: spec.placeholder, action: "field-change" })
        + "</div>";
    }

    bindReactivity() {
      const onchange = this.service("onchange");
      const spec = Object.create(null);
      for (const f of this.layout.fields) if (f.onChange) spec[f.name] = f.onChange;
      this.record.registerOnchange(this.layout.fields.map((f) => f.name), (rec, field) => {
        if (!this.mounted) return Promise.resolve(null);
        this.refreshModifiers();
        return onchange.run(rec, field, spec).then((result) => {
          if (!result || !this.mounted) return null;
          this.syncControls();
          this.refreshModifiers();
          return result;
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
      });
    }

    syncControls() {
      if (!this.el || !this.record) return;
      this.el.querySelectorAll("[name]").forEach((el) => {
        const value = this.record.get(el.name);
        if (el.type === "checkbox") el.checked = value === true || value === "true" || value === 1;
        else el.value = value == null ? "" : String(value);
      });
    }

    refreshModifiers() {
      if (!this.el || !this.record) return;
      for (const spec of this.layout.fields) {
        const wrap = this.el.querySelector('[data-field-wrap="' + spec.name + '"]');
        if (!wrap) continue;
        const meta = this.fields[spec.name] || {};
        const mods = sdk.Modifier.evaluate(spec.modifiers, this.record, this.modifierEnv(this.record));
        wrap.classList.toggle("is-hidden", !!(mods.invisible || spec.invisible));
        const el = wrap.querySelector("[name]");
        if (el) {
          el.disabled = !!(mods.readonly || spec.readonly || (meta.readonly && !this.record.id));
          el.required = !!(mods.required || spec.required) && !el.disabled;
        }
      }
      const bar = this.el.querySelector(".actions");
      if (!bar) return;
      bar.querySelectorAll("button[data-object-button]").forEach((b) => b.remove());
      const anchor = bar.firstChild;
      for (const b of this.visibleButtons("form", this.record)) {
        const holder = document.createElement("div");
        holder.innerHTML = this.buttonHtml(b, this.record.id);
        bar.insertBefore(holder.firstChild, anchor);
      }
    }

    loadRelationalOptions() {
      if (!this.el) return [];
      return Array.from(this.el.querySelectorAll("select[data-relational]")).map((el) => {
        const comodel = el.dataset.relational;
        if (!comodel) return Promise.resolve();
        return this.dataset.searchRead(comodel, [], [], "", 100, 0).then((d) => {
          const rows = d.records || [];
          const current = this.record.get(el.name);
          const option = (v, label) => '<option value="' + escapeHtml(v) + '"'
            + (String(current) === String(v) ? " selected" : "") + ">" + escapeHtml(label) + "</option>";
          el.innerHTML = '<option value="">None</option>' + rows.map((r) =>
            option(r.id, r.display_name || r.name || "#" + r.id)).join("")
            + (current && !rows.some((r) => String(r.id) === String(current))
              ? option(current, "#" + current) : "");
        }).catch(() => null);
      });
    }

    onAction(action, event, target) {
      if (action === "field-change") {
        const meta = this.fields[target.name] || {};
        this.record.set(target.name, runtime.widgets.read(target, meta));
        return;
      }
      if (action === "cancel") return this.close();
      if (action === "save") return this.save();
      if (action === "delete") {
        this.dataset.callKw(this.model, "unlink", [[this.id]], {}).then(() => {
          this.close();
          this.notify("Deleted", "ok");
          this.refreshActiveView();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
        return;
      }
      if (action === "object-button") {
        this.invokeObjectButton(target, [this.record.id], this.el.parentNode);
      }
    }

    save() {
      if (!this.record) return;
      this.el.querySelectorAll("[name]").forEach((el) =>
        this.record.set(el.name, runtime.widgets.read(el, this.fields[el.name] || {})));
      for (const spec of this.layout.fields) {
        const wrap = this.el.querySelector('[data-field-wrap="' + spec.name + '"]');
        if (!wrap || wrap.classList.contains("is-hidden")) continue;
        const el = wrap.querySelector("[name]");
        const v = this.record.get(spec.name);
        if (el && el.required && !el.disabled && (v === null || v === undefined || v === "" || v === false))
          return this.notify((spec.string || this.fieldLabel(spec.name)) + " is required", "warn");
      }
      this.record.save(this.service("session").context()).then(() => {
        this.close();
        this.notify(this.id ? "Saved" : "Created", "ok");
        this.refreshActiveView();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    close() {
      if (this.props.builder) this.props.builder.destroy();
      else this.unmount();
      const modal = document.getElementById("modal");
      if (modal) modal.hidden = true;
    }
  }

  runtime.FormView = FormView;
  runtime.viewRegistry.add("form", FormView, { sequence: 20 });
})();
