import * as sdk from "../sdk/index.js";
import { ViewComponent } from "./view.js";

const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml;
  const findByAttr = runtime.findByAttr;

  /** Form component: grouped arch layout, reactive modifiers, onchange and save. */
  class FormView extends ViewComponent {
    static get viewType() { return "form"; }
    static get template() { return "web.FormView"; }

    constructor(props, env) {
      super(props, env);
      this.id = props.resId || null;
      this.record = null;
      this.layout = null;
      this.ready = false;
      this.attachments = [];
      this.chatter = [];
      this.chatterEnabled = false;
      this._chatterSlot = null;
      this._fieldComponents = Object.create(null);
      this._archWidgetSlots = Object.create(null);
      this._archWidgetWarned = new Set();
      this.delegate("change", "[data-action='attachment-upload']", (e, target) =>
        this.onAttachmentUpload(e, target));
      this.delegate("click", "[data-action='chatter-post']", (e, target) =>
        this.onChatterPost(e, target));
    }

    onMounted() {
      const fields = this.layoutFields();
      const before = this.id
        ? this.dataset.searchRead(this.model, [["id", "=", this.id]], fields, "", 1, 0)
            .then((d) => {
              this.chatterEnabled = Boolean(d && d.chatter);
              return (d.records || [])[0] || {};
            })
        : Promise.resolve(this.defaultValues(fields));
      before.then((row) => {
        this.record = new sdk.RecordProxy(this.model, row, this.client, this.fields);
        this.layout = sdk.ArchCompiler.layout(this.props.irByType.form, "form",
          this._subviewOptions());
        this.binder = new runtime.FieldBinder(this.record, this.binderFields(), {
          onChange: () => this.refreshModifiers()
        });
        this.ready = true;
        this.render();
        if (typeof this.props.onFormTitle === "function")
          this.props.onFormTitle(this.formTitle());
        this.bindReactivity();
        this.loadRelationalOptions();
        this.loadAttachments();
        this.loadChatter();
        this._keyTarget = this.props.dialog
          ? (this.el && this.el.parentNode) : document;
        this._keydown = (e) => {
          if ((e.ctrlKey || e.metaKey) && e.key === "s") {
            e.preventDefault();
            this.save();
          } else if (e.key === "Escape") this.close();
        };
        if (this._keyTarget) this._keyTarget.addEventListener("keydown", this._keydown);
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    onWillUnmount() {
      this.unmountEmbeddedChatter();
      for (const name of Object.keys(this._fieldComponents || {}))
        delete this._fieldComponents[name];
      for (const key of Object.keys(this._archWidgetSlots || {})) {
        const child = this._archWidgetSlots[key];
        if (child) child.unmount();
        delete this._archWidgetSlots[key];
      }
      if (this.binder) this.binder.dispose();
      this.binder = null;
      if (this._keyTarget && this._keydown)
        this._keyTarget.removeEventListener("keydown", this._keydown);
      this._keyTarget = null;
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

    /** Odoo statusbar uses a selection field, preferring state or widget="statusbar". */
    statusbarField() {
      const candidates = this.layout.fields.filter((spec) => {
        const meta = this.fields[spec.name] || {};
        return meta.type === "selection" && Array.isArray(meta.selection) && meta.selection.length;
      });
      if (!candidates.length) return null;
      const chosen = candidates.find((s) => s.name === "state" || s.widget === "statusbar")
        || candidates[0];
      return { spec: chosen, meta: this.fields[chosen.name] || {} };
    }

    statusbarPills() {
      const found = this.statusbarField();
      if (!found) return [];
      const value = this.record.get(found.spec.name);
      const current = value == null ? "" : String(value);
      return found.meta.selection.map((option) => {
        const [code, label] = Array.isArray(option)
          ? [option[0], option[1] || option[0]] : [option, option];
        const stateClass = code === "done" ? " o_state_done"
          : (code === "cancel" || code === "cancelled" ? " o_state_cancelled" : "");
        return { field: found.spec.name, code: code, label: label,
          stateClass: stateClass, active: String(code) === current };
      });
    }

    statusbarPillElements() {
      return this.statusbarPills().map((pill) => runtime.dom.create("button",
        { type: "button",
          class: "o_statusbar_pill" + (pill.active ? " active" : "") + pill.stateClass,
          "data-action": "statusbar", "data-field": pill.field,
          "data-value": pill.code }, String(pill.label)));
    }

    /** §10.4.3 form button_box stat buttons and nested statinfo fields. */
    buttonBoxButtons() {
      if (this.props.dialog || !this.record) return [];
      const ir = this.props && this.props.irByType ? this.props.irByType.form : this.ir;
      const box = sdk.ArchCompiler.buttonBox(ir);
      if (!box) return [];
      const id = this.record.id;
      return box.buttons.filter((b) => !b.modifiers
        || !sdk.Modifier.evaluate(b.modifiers, this.record, this.modifierEnv(this.record)).invisible)
        .map((b) => {
        const meta = b.stat ? (this.fields[b.stat.name] || {}) : {};
        const value = b.stat ? this.record.get(b.stat.name) : null;
        return {
          cls: "o_stat_button " + b.cls,
          disabled: Boolean(b.disabled),
          icon: b.icon,
          action: b.type === "url" ? "url-button" : "object-button",
          objectButton: b.type === "object" ? b.name : "",
          buttonType: b.type,
          buttonAction: b.action,
          url: b.url,
          context: b.context,
          ids: id == null ? "[]" : "[" + Number(id) + "]",
          string: b.string || (b.stat ? (b.stat.string || meta.string || "") : ""),
          statValue: b.stat ? runtime.widgets.format(value, meta) : "",
          statLabel: b.stat ? (b.stat.string || meta.string || b.stat.name) : b.string
        };
      });
    }

    formTitle() {
      const singular = String(this.model).split(".").pop().replace(/_/g, " ");
      return (this.id && (this.record.get("name") || this.record.get("display_name")))
        || ("New " + singular.charAt(0).toUpperCase() + singular.slice(1));
    }

    formGroups() {
      return (this.layout && this.layout.groups) || [];
    }

    /** §10.4 semantic.active_actions: arch root create/edit/delete/duplicate flags. */
    activeActions() {
      if (this.props && this.props.activeActions) return this.props.activeActions;
      return sdk.ArchCompiler.activeActions(this.props && this.props.irByType
        ? this.props.irByType.form : this.ir);
    }

    /** §10.4 polymorph.widget_component: arch <widget name> resolves only view_widgets. */
    archWidgets() {
      const ir = this.props && this.props.irByType ? this.props.irByType.form : this.ir;
      const nodes = sdk.ArchCompiler.widgetNodes(ir, "form");
      const category = sdk.registry.category("view_widgets");
      return nodes.map((node) => {
        const entry = category.contains(node.name) ? category.get(node.name) : null;
        if (!entry) {
          if (!this._archWidgetWarned.has(node.name)) {
            this._archWidgetWarned.add(node.name);
            if (typeof console !== "undefined" && typeof console.warn === "function")
              console.warn("Missing arch widget: " + node.name);
          }
          return { name: node.name, missing: true, label: node.name };
        }
        return { name: node.name, missing: false,
          label: entry.displayName || node.label || node.name, entry: entry, attrs: node.attrs };
      });
    }

    /** §10.4 polymorph.widget_component: mount registered view_widgets in their arch slots. */
    mountArchWidgets() {
      const descriptors = this.archWidgets();
      const wanted = new Set(descriptors.filter((w) => !w.missing).map((w) => "arch-widget:" + w.name));
      for (const key of Object.keys(this._archWidgetSlots || {})) {
        if (!wanted.has(key)) {
          const child = this._archWidgetSlots[key];
          if (child) child.unmount();
          this.children = this.children.filter((entry) => entry.child !== child);
          delete this._archWidgetSlots[key];
        }
      }
      for (const widget of descriptors) {
        if (widget.missing || !widget.entry) continue;
        const slot = "arch-widget:" + widget.name;
        if (this._archWidgetSlots[slot]) continue;
        const entry = widget.entry;
        const props = { name: widget.name, attrs: widget.attrs || {},
          record: this.record, env: this.env };
        let child = null;
        if (typeof entry === "function" && entry.prototype instanceof runtime.Component) {
          child = new entry(props, this.env);
        } else if (entry && typeof entry.mount === "function") {
          child = {
            mounted: false, el: null,
            mount: (host) => child.mountInto(host),
            mountInto: (host) => {
              if (child.mounted) child.unmount();
              child.el = entry.mount(host, props) || host;
              child.mounted = true;
            },
            unmount: () => {
              if (child.mounted && typeof entry.unmount === "function") entry.unmount();
              child.mounted = false;
              child.el = null;
            }
          };
        } else if (entry && typeof (entry.render || entry.html) === "function") {
          const paint = (host) => {
            host.textContent = "";
            const rendered = typeof entry.render === "function"
              ? entry.render(props) : entry.html(props);
            if (typeof rendered === "string") host.textContent = rendered;
            else if (rendered && typeof rendered === "object") host.appendChild(rendered);
          };
          child = {
            mounted: false, el: null,
            mount: (host) => child.mountInto(host),
            mountInto: (host) => { paint(host); child.el = host; child.mounted = true; },
            unmount: () => { child.mounted = false; child.el = null; }
          };
        }
        if (!child) continue;
        this._archWidgetSlots[slot] = child;
        this.add(child, slot);
      }
      this.mountChildren();
    }

    get readonly() { return !!this.props.readonly; }

    // Record reads in html() must not install a render effect: FieldBinder and
    // bindModifiers own fine-grained DOM updates so editing never loses focus.
    static get autoRender() { return false; }

    render() {
      return this.renderNow();
    }

    afterRender() {
      this.syncFieldComponents();
      if (this.binder && this.el) this.binder.rebind(this.el);
      if (this._modifierDispose) {
        this._modifierDispose();
        this._modifierDispose = null;
      }
      if (this.record && this.layout && this.el) this.bindModifiers();
      this.mountArchWidgets();
      this.mountEmbeddedChatter();
    }

    setReadonly(flag) {
      this.updateProps({ readonly: !!flag });
      this.refreshModifiers();
      return this;
    }

    fieldMeta(spec) {
      const name = spec && spec.name;
      if (!name || !Object.prototype.hasOwnProperty.call(this.fields || {}, name))
        throw new Error('"' + this.model + '"."' + name + '" field is undefined.');
      const meta = this.fields[name] || {};
      const component = spec && spec.component;
      const widget = spec && spec.widget;
      return (component || widget)
        ? Object.assign({}, meta, { component: component || "", widget: widget || "" }) : meta;
    }

    /** Field metadata with arch selector overrides, used by the two-way binder. */
    binderFields() {
      const fields = Object.assign(Object.create(null), this.fields || {});
      for (const spec of (this.layout && this.layout.fields) || []) {
        if (!spec || !(spec.component || spec.widget)) continue;
        fields[spec.name] = Object.assign({}, fields[spec.name] || {},
          { component: spec.component || "", widget: spec.widget || "" });
      }
      return fields;
    }

    ensureFieldComponent(spec, Widget, props) {
      let component = this._fieldComponents[spec.name];
      if (component && component.constructor !== Widget) {
        component.unmount();
        this.children = this.children.filter((entry) => entry.child !== component);
        component = null;
      }
      if (!component) {
        component = new Widget(props, this.env);
        this._fieldComponents[spec.name] = component;
        this.add(component, "field:" + spec.name);
      } else {
        component.updateProps(props);
      }
      return component;
    }

    syncFieldComponents() {
      for (const name of Object.keys(this._fieldComponents || {})) {
        const component = this._fieldComponents[name];
        if (component && component.mounted && typeof component.syncFromRecord === "function")
          component.syncFromRecord();
      }
    }

    prepareField(spec) {
      const meta = this.fieldMeta(spec);
      const mods = sdk.Modifier.evaluate(spec.modifiers, this.record, this.modifierEnv(this.record));
      const readonly = Boolean(this.readonly || mods.readonly || spec.readonly || meta.readonly
        || (meta.compute && !meta.inverse));
      const required = Boolean(mods.required || spec.required || (meta && meta.required)) && !readonly;
      const invisible = Boolean(mods.invisible || spec.invisible);
      const label = spec.string || this.fieldLabel(spec.name);
      const options = { placeholder: spec.placeholder, action: "field-change",
        names: this.names, widget: spec.component || spec.widget || "" };
      const Widget = runtime.widgets.component(meta);
      if (Widget) {
        this.ensureFieldComponent(spec, Widget, {
          name: spec.name, meta: meta, record: this.record,
          readonly: readonly, required: required,
          placeholder: spec.placeholder || null, options: options, label: label,
          names: this.names, fieldInfo: spec.fieldInfo || null
        });
      }
      return { component: Boolean(Widget), invisible: invisible, readonly: readonly,
        required: required, label: label, meta: meta, options: options,
        fieldInfo: spec.fieldInfo || null };
    }

    _subviewOptions() {
      return { isSmall: () => runtime.isSmall(), fields: this.fields,
        relatedFields: this.props.relatedFields || {} };
    }

    /** JWC-VIEW-007: embedded subview specs for relation fields in this form arch. */
    embeddedSubviews() {
      return sdk.ArchCompiler.embeddedSubviews(this.props.irByType.form, "form",
        this._subviewOptions());
    }

    fallbackFieldHtml(spec) {
      const state = this.prepareField(spec);
      const sub = state.fieldInfo;
      const subview = sub && sub.useSubView
        ? ' data-subview="' + escapeHtml(spec.name) + '" data-view-mode="'
          + escapeHtml(sub.viewMode) + '" data-limit="'
          + escapeHtml(String(sub.views[sub.viewMode] ? sub.views[sub.viewMode].limit : 40)) + '"'
        : "";
      return runtime.markSafe('<div class="field' + (state.invisible ? " is-hidden" : "") + '" data-field-wrap="'
        + escapeHtml(spec.name) + '"' + subview + '><label class="o_form_label">'
        + escapeHtml(state.label) + (state.required ? " *" : "") + "</label>"
        + runtime.widgets.html(spec.name, state.meta, this.record.get(spec.name), state.readonly,
          state.required, state.options)
        + "</div>");
    }

    bindReactivity() {
      const onchange = this.service("onchange");
      const spec = Object.create(null);
      for (const f of this.layout.fields) if (f.onChange) spec[f.name] = f.onChange;
      this.record.registerOnchange(this.layout.fields.map((f) => f.name), (rec, field) => {
        if (!this.mounted) return Promise.resolve(null);
        return onchange.run(rec, field, spec).then((result) => {
          if (!result || !this.mounted) return null;
          // Reactive effects sync controls and modifiers from setSilent diffs.
          return result;
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
      });
    }

    syncControls() {
      if (this.binder) this.binder.syncAll();
    }

    /** Declarative modifier effect: auto-tracks every field referenced by invisible/readonly/required. */
    bindModifiers() {
      this._modifierDispose = this.effect(() => {
        if (!this.el || !this.record) return;
        for (const spec of this.layout.fields) {
          const wrap = findByAttr(this.el, "data-field-wrap", spec.name);
          if (!wrap) continue;
          const meta = this.fields[spec.name] || {};
          const mods = sdk.Modifier.evaluate(spec.modifiers, this.record, this.modifierEnv(this.record));
          wrap.classList.toggle("is-hidden", !!(mods.invisible || spec.invisible));
          const el = wrap.querySelector("[name]");
          if (el) {
            el.disabled = !!(this.readonly || mods.readonly || spec.readonly || meta.readonly
              || (meta.compute && !meta.inverse));
            el.required = !!(mods.required || spec.required || meta.required) && !el.disabled;
          }
        }
        const bar = this.el.querySelector(this.props.dialog ? ".actions" : ".o_statusbar_buttons");
        if (!bar) return;
        bar.querySelectorAll("button[data-object-button], button[data-action='url-button']")
          .forEach((b) => b.remove());
        const anchor = bar.firstChild;
        for (const b of (this.id ? this.visibleButtons("form", this.record) : [])) {
          const button = this.buttonElement(b, this.record.id);
          if (button) bar.insertBefore(button, anchor);
        }
      });
    }

    refreshModifiers() {
      if (sdk.Reactive) sdk.Reactive.flush();
    }

    loadRelationalOptions() {
      if (!this.el) return [];
      const jobs = Array.from(this.el.querySelectorAll("select[data-relational]")).map((el) => {
        const comodel = el.dataset.relational;
        if (!comodel) return Promise.resolve();
        return this.dataset.searchRead(comodel, [], [], "", 100, 0).then((d) => {
          const rows = d.records || [];
          const current = this.record.get(el.name);
          const option = (v, label, selected) => runtime.dom.create("option",
            { value: v == null ? "" : String(v), selected: !!selected },
            String(label == null ? "" : label));
          const extra = current && !rows.some((r) => String(r.id) === String(current))
            ? [option(current, "#" + current, true)] : [];
          runtime.dom.replace(el, [option("", "None")].concat(rows.map((r) =>
            option(r.id, r.display_name || r.name || "#" + r.id,
              String(current) === String(r.id))), extra));
        }).catch(() => null);
      });
      for (const box of this.el.querySelectorAll(".o_x2many")) {
        const field = box.dataset.x2many;
        const comodel = box.dataset.comodel;
        const meta = this.fields[field] || {};
        const ids = Array.isArray(this.record.get(field)) ? this.record.get(field) : [];
        if (comodel && ids.length && this.names && typeof this.names.load === "function")
          jobs.push(this.names.load(comodel, ids).then(() => {
            if (this.mounted) this.render();
          }).catch(() => null));
        const add = box.querySelector("select.o_x2many_add");
        if (!add || !comodel) continue;
        jobs.push(this.dataset.searchRead(comodel, [], [], "", 100, 0).then((d) => {
          const selected = new Set(ids.map(Number));
          const option = (v, label) => runtime.dom.create("option",
            { value: v == null ? "" : String(v) }, String(label == null ? "" : label));
          runtime.dom.replace(add, [option("", "Add line...")].concat((d.records || [])
            .filter((r) => !selected.has(Number(r.id)))
            .map((r) => option(r.id, r.display_name || r.name || "#" + r.id))));
        }).catch(() => null));
      }
      return Promise.all(jobs);
    }

    /** Odoo chatter-style attachment list with safe download links and upload input. */
    attachmentPanel() {
      return Boolean(this.id && sdk.AttachmentManager);
    }

    attachmentLinks() {
      if (!this.attachmentPanel()) return [];
      return (this.attachments || []).map((row) => {
        const url = sdk.Attachment.downloadUrl(row.id);
        return url ? { url: url, name: row.name || "attachment" } : null;
      }).filter(Boolean);
    }

    loadAttachments() {
      if (!this.id || !sdk.AttachmentManager || !this.client) return Promise.resolve();
      const manager = new sdk.AttachmentManager(this.client);
      return manager.list(this.model, this.id).then((rows) => {
        if (!this.mounted) return;
        this.attachments = rows || [];
        const panel = this.el && this.el.querySelector(".o_attachments");
        if (panel) this.refreshAttachmentsPanel(panel);
      }).catch(() => null);
    }

    refreshAttachmentsPanel(panel) {
      const list = panel.querySelector(".o_attachment_list");
      if (!list) return;
      list.textContent = "";
      for (const row of this.attachments || []) {
        const url = sdk.Attachment.downloadUrl(row.id);
        if (!url) continue;
        const li = document.createElement("li");
        li.className = "o_attachment";
        const a = document.createElement("a");
        a.setAttribute("href", url);
        a.setAttribute("download", String(row.name || "attachment"));
        a.textContent = String(row.name || "attachment");
        li.appendChild(a);
        list.appendChild(li);
      }
    }

    onAttachmentUpload(event, target) {
      const file = target && target.files && target.files[0];
      if (!file || !sdk.AttachmentManager) return;
      const manager = new sdk.AttachmentManager(this.client);
      manager.uploadFile(this.model, this.id, file)
        .then(() => this.loadAttachments())
        .then(() => this.notify("Attached", "ok"))
        .catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    embeddedChatterComponent() {
      const registry = window.jodooComponents;
      if (!registry || typeof registry.get !== "function") return null;
      const component = registry.get("mail.chatter", null);
      return component && typeof component.mount === "function" ? component : null;
    }

    mountEmbeddedChatter() {
      if (!this.el || !this.chatterEnabledForRecord()) return;
      if (!runtime.findByAttr(this.el, "data-slot", "chatter")) return;
      if (!this.embeddedChatterComponent()) return;
      if (!this._chatterSlot) {
        const component = this.embeddedChatterComponent();
        const payload = { embedded: true,
          params: { model: this.model, res_id: this.id } };
        const slot = {
          _instance: null,
          _host: null,
          mount: (container) => {
            slot.mountInto(container);
            return slot;
          },
          mountInto: (host) => {
            if (slot._host === host && slot._instance) return;
            slot.unmount();
            try {
              slot._instance = component.mount(host, payload, window.jodoo || null);
              slot._host = host;
            } catch (e) {
              slot._instance = null;
              slot._host = null;
              this.notify(e && e.message ? e.message : e, "error");
            }
          },
          unmount: () => {
            const mounted = slot._instance;
            slot._instance = null;
            slot._host = null;
            if (mounted && typeof mounted.unmount === "function") {
              try { mounted.unmount(); } catch (e) { /* already detached */ }
            }
          }
        };
        this._chatterSlot = slot;
        this.add(slot, "chatter");
      }
      this.mountChildren();
    }

    unmountEmbeddedChatter() {
      if (this._chatterSlot) this._chatterSlot.unmount();
    }

    /** Odoo chatter panel: tracked notifications, user comments and a note composer. */
    chatterEnabledForRecord() {
      return Boolean(this.id && this.chatterEnabled && this.client);
    }

    chatterMessageElements() {
      return (this.chatter || []).map((m) => {
        const kind = m.message_type === "notification" ? "notification" : "comment";
        const item = runtime.dom.create("li",
          { class: "o_chatter_message o_chatter_" + kind });
        if (m.subject) item.appendChild(runtime.dom.create("strong", { text: m.subject }));
        if (m.body) item.appendChild(runtime.dom.create("div",
          { class: "o_chatter_body", text: m.body }));
        if (m.tracked_field) item.appendChild(runtime.dom.create("span",
          { class: "o_chatter_tracked", text: String(m.tracked_field) + ": "
            + String(m.old_value == null ? "" : m.old_value) + " → "
            + String(m.new_value == null ? "" : m.new_value) }));
        return item;
      });
    }

    chatterMessageDescriptors() {
      return (this.chatter || []).map((m) => {
        const kind = m.message_type === "notification" ? "notification" : "comment";
        return {
          kind: kind,
          subject: m.subject || "",
          body: m.body || "",
          tracked_field: m.tracked_field || "",
          trackedText: m.tracked_field ? String(m.tracked_field) + ": "
            + String(m.old_value == null ? "" : m.old_value) + " → "
            + String(m.new_value == null ? "" : m.new_value) : ""
        };
      });
    }

    loadChatter() {
      if (!this.chatterEnabledForRecord()) return Promise.resolve();
      if (this.embeddedChatterComponent()) return Promise.resolve();
      return this.client.callKw("mail.message", "search_read",
        [[["model", "=", this.model], ["res_id", "=", this.id]],
          ["body", "subject", "message_type", "tracked_field", "old_value", "new_value"]],
        { order: "id desc", limit: 50 })
        .then((rows) => {
          if (!this.mounted) return;
          this.chatter = Array.isArray(rows) ? rows : [];
          const panel = this.el && this.el.querySelector(".o_chatter");
          if (panel) this.refreshChatterPanel(panel);
        }).catch(() => null);
    }

    refreshChatterPanel(panel) {
      const list = panel.querySelector(".o_chatter_messages");
      if (list) runtime.dom.replace(list, this.chatterMessageElements());
    }

    onChatterPost(event, target) {
      if (!this.chatterEnabledForRecord()) return;
      const field = this.el && this.el.querySelector("[data-action='chatter-body']");
      const body = field ? String(field.value || "").trim() : "";
      if (!body) return;
      this.client.rpc(this.model, "message_post",
        [[this.id], body, "mail.mt_comment", this.formTitle()])
        .then(() => {
          if (field) field.value = "";
          return this.loadChatter();
        })
        .then(() => this.notify("Message posted", "ok"))
        .catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    onAction(action, event, target) {
      if (action === "statusbar") {
        const field = target.dataset.field;
        const value = target.dataset.value;
        let control = null;
        for (const el of this.el.querySelectorAll("[data-field-wrap] [name]"))
          if (el.name === field) { control = el; break; }
        if (control) control.value = value;
        this.onAction("field-change", event,
          control || { name: field, value: value });
        const bar = this.el.querySelector(".o_form_statusbar");
        if (bar) {
          const status = bar.querySelector(".o_statusbar_status");
          if (status) runtime.dom.replace(status, this.statusbarPillElements());
          this.refreshModifiers();
        }
        return;
      }
      if (action === "field-change") {
        const spec = this.layout.fields.find((f) => f.name === target.name);
        const meta = spec ? this.fieldMeta(spec) : (this.fields[target.name] || {});
        this.record.set(target.name, runtime.widgets.read(target, meta));
        if (target.getAttribute("aria-invalid") === "true")
          this.clearFieldError(target.name);
        return;
      }
      if (action === "x2many-add" || action === "x2many-remove") {
        const field = target.dataset.field;
        const box = target.closest ? target.closest(".o_x2many") : null;
        const hidden = box && box.querySelector('input[type="hidden"][name]');
        if (!hidden) return;
        const spec = this.layout.fields.find((f) => f.name === field);
        const meta = spec ? this.fieldMeta(spec) : (this.fields[field] || {});
        const current = runtime.widgets.read(hidden, meta);
        let next;
        if (action === "x2many-add") {
          const id = Number(target.value);
          next = Number.isSafeInteger(id) && id > 0 && !current.includes(id)
            ? current.concat([id]) : current;
          target.value = "";
        } else {
          const id = Number(target.dataset.id);
          next = current.filter((v) => v !== id);
        }
        hidden.value = JSON.stringify(next);
        this.onAction("field-change", event, hidden);
        this.render();
        this.loadRelationalOptions();
        return;
      }
      if (action === "x2many-move") {
        const field = target.dataset.field;
        const box = target.closest ? target.closest(".o_x2many") : null;
        const hidden = box && box.querySelector('input[type="hidden"][name]');
        if (!hidden) return;
        const spec = this.layout.fields.find((f) => f.name === field);
        const meta = spec ? this.fieldMeta(spec) : (this.fields[field] || {});
        const current = runtime.widgets.read(hidden, meta);
        const index = current.indexOf(Number(target.dataset.id));
        const nextIndex = index + (target.dataset.direction === "down" ? 1 : -1);
        if (index < 0 || nextIndex < 0 || nextIndex >= current.length) return;
        const next = current.slice();
        const moved = next[index];
        next[index] = next[nextIndex];
        next[nextIndex] = moved;
        hidden.value = JSON.stringify(next);
        this.onAction("field-change", event, hidden);
        this.render();
        return;
      }
      if (action === "priority-set" || action === "color-set") {
        const box = target.closest ? target.closest(action === "priority-set" ? ".o_priority" : ".o_color_picker") : null;
        const hidden = box && box.querySelector('input[type="hidden"][name]');
        if (!hidden) return;
        const value = Number(target.dataset.value);
        hidden.value = String(action === "priority-set" && Number(hidden.value) === value ? 0 : value);
        this.onAction("field-change", event, hidden);
        this.render();
        return;
      }
      if (action === "cancel") return this.close();
      if (action === "save") return this.save();
      if (action === "delete") {
        if (this.activeActions().delete === false) return;
        this.dataset.callKw(this.model, "unlink", [[this.id]], {}).then(() => {
          this.close();
          this.notify("Deleted", "ok");
          if (this.props.dialog) this.refreshActiveView();
        }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
        return;
      }
      if (action === "object-button") {
        this.invokeObjectButton(target, [this.record.id],
          this.props.dialog ? this.el.parentNode : null);
      }
    }

    /** Required-field validation marks the offending control and focuses it. */
    clearFieldError(name) {
      if (!this.el) return;
      const wrap = findByAttr(this.el, "data-field-wrap", name);
      const targets = wrap ? [wrap].concat(Array.from(wrap.querySelectorAll("[name]"))) : [];
      for (const el of targets) {
        el.classList.remove("o_field_invalid");
        el.removeAttribute("aria-invalid");
      }
    }
    clearFieldErrors() {
      if (!this.el) return;
      this.el.querySelectorAll("[data-field-wrap].o_field_invalid").forEach((wrap) =>
        this.clearFieldError(wrap.getAttribute("data-field-wrap")));
    }
    markFieldError(name) {
      const wrap = findByAttr(this.el, "data-field-wrap", name);
      if (!wrap) return null;
      wrap.classList.add("o_field_invalid");
      const control = wrap.querySelector("[name]");
      if (control) {
        control.classList.add("o_field_invalid");
        control.setAttribute("aria-invalid", "true");
      }
      return control;
    }

    save() {
      if (!this.record) return;
      this.clearFieldErrors();
      this.el.querySelectorAll("[data-field-wrap] [name]").forEach((el) => {
        const spec = this.layout.fields.find((f) => f.name === el.name);
        const meta = spec ? this.fieldMeta(spec) : (this.fields[el.name] || {});
        if (meta.compute && !meta.inverse) return;
        this.record.set(el.name, runtime.widgets.read(el, meta));
      });
      for (const spec of this.layout.fields) {
        const wrap = findByAttr(this.el, "data-field-wrap", spec.name);
        if (!wrap || wrap.classList.contains("is-hidden")) continue;
        const el = wrap.querySelector("[name]");
        const v = this.record.get(spec.name);
        if (el && el.required && !el.disabled && (v === null || v === undefined || v === "" || v === false)) {
          const message = (spec.string || this.fieldLabel(spec.name)) + " is required";
          const control = this.markFieldError(spec.name);
          if (control && typeof control.focus === "function") control.focus();
          return this.notify(message, "warn");
        }
      }
      const created = !this.id;
      this.record.save(this.service("session").context()).then((id) => {
        this.syncControls();
        if (created && id != null && typeof this.props.onFormCreated === "function") {
          this.props.onFormCreated(id);
          this.notify("Created", "ok");
          return;
        }
        this.close();
        this.notify(this.id || id ? "Saved" : "Created", "ok");
        if (this.props.dialog) this.refreshActiveView();
      }).catch((e) => this.notify(e && e.message ? e.message : e, "error"));
    }

    close() {
      if (this.props.onFormClose) {
        this.props.onFormClose();
        if (!this.props.dialog) this.refreshActiveView();
        return;
      }
      if (this.props.builder) this.props.builder.destroy();
      else this.unmount();
      const modal = document.getElementById("modal");
      if (modal) modal.hidden = true;
    }
  }

  runtime.FormView = FormView;
  runtime.viewRegistry.add("form", FormView, { sequence: 20 });
export { FormView };
