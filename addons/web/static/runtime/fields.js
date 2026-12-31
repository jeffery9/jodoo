const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml || ((v) => String(v == null ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;"));
  const BaseComponent = typeof runtime.Component === "function" ? runtime.Component
    : class StandaloneComponent {
        constructor(props, env) {
          this.props = props || {};
          this.env = env || null;
          this.el = null;
          this.mounted = false;
        }
        html() { return ""; }
        templateScope() { return this; }
      };

  /** Default field components are registered by field type (char, boolean, ...). */
  function registerFieldComponent(name, component, options) {
    const target = runtime.fieldComponentRegistry || runtime.widgetRegistry;
    target.add(name, component, options);
    return runtime;
  }
  function markSafe(markup) {
    if (typeof runtime.markSafe === "function") return runtime.markSafe(markup);
    return String(markup == null ? "" : markup);
  }
  function fieldComponentForType(type) {
    const registry = runtime.fieldComponentRegistry || runtime.widgetRegistry;
    if (!registry || typeof registry.find !== "function") return null;
    return registry.find(type || "char") || null;
  }
  function defaultFieldComponent(type) {
    return fieldComponentForType(type) || fieldComponentForType("char");
  }
  function warnField(message) {
    const logger = typeof console !== "undefined" && console ? console : null;
    if (logger && typeof logger.warn === "function") logger.warn(message);
  }
  function fieldDescriptor(entry) {
    return entry && typeof entry === "object" && entry.component ? entry : { component: entry };
  }
  /**
   * Odoo 20 field widget resolution over the unified `fields` category.
   * Prefix chain: [jsClass, viewType, '']; explicit selectors (`component`
   * takes precedence over `widget`) precede field-type keys; a `supportedTypes`
   * mismatch warns and returns the resolved widget; missing selectors warn and
   * fall through to the field-type entry, then to the default display component.
   */
  function getFieldFromRegistry(fieldType, widget, viewType, jsClass, component) {
    const registry = runtime.widgetRegistry || runtime.fieldComponentRegistry;
    const type = typeof fieldType === "string" && fieldType ? fieldType : "char";
    const prefixes = [jsClass, viewType]
      .filter((p) => typeof p === "string" && p)
      .map((p) => p + ".").concat([""]);
    const find = registry && typeof registry.find === "function"
      ? (key) => registry.find(key) : () => null;
    const selector = typeof component === "string" && component ? component
      : (typeof widget === "string" && widget ? widget : null);
    if (selector) {
      for (const prefix of prefixes) {
        const entry = find(prefix + selector);
        if (!entry) continue;
        if (entry.supportedTypes && !entry.supportedTypes.includes(type))
          warnField("The widget: " + selector + " don't support the type " + type);
        return fieldDescriptor(entry);
      }
      warnField("Missing widget: " + selector + " for field of type " + type);
    }
    for (const prefix of prefixes) {
      const entry = find(prefix + type);
      if (entry) return fieldDescriptor(entry);
    }
    return { component: FieldChar };
  }
  function isFieldComponent(widget) {
    return typeof widget === "function" && widget.prototype instanceof FieldComponent;
  }
  /** Accepts both [code, label] pairs and the server's flat selection string lists. */
  function selectionOptions(meta) {
    return (meta && Array.isArray(meta.selection) ? meta.selection : []).map((s) =>
      Array.isArray(s) ? [s[0], s[1] || s[0]] : [s, s]);
  }
  function selectionOptionDescriptors(meta, value) {
    const pairs = selectionOptions(meta);
    const matched = pairs.some(([code]) => String(value) === String(code));
    return pairs.map(([code, label], i) => ({
      code: code, label: label,
      selected: matched ? String(value) === String(code) : i === 0
    }));
  }
  /** Parses [1,2] / JSON / scalar ids from an x2many control without eval. */
  function parseIds(value) {
    if (Array.isArray(value))
      return value.map(Number).filter((n) => Number.isSafeInteger(n) && n > 0);
    if (typeof value === "number")
      return Number.isSafeInteger(value) && value > 0 ? [value] : [];
    if (typeof value === "string" && value.trim()) {
      try {
        const parsed = JSON.parse(value);
        return Array.isArray(parsed)
          ? parsed.map(Number).filter((n) => Number.isSafeInteger(n) && n > 0) : [];
      } catch (e) { return []; }
    }
    return [];
  }
  const x2manyWrite = (el, value) => {
    const next = JSON.stringify(parseIds(value));
    if (el.value !== next) el.value = next;
  };
  function x2manyFlags(meta, options) {
    const opts = options || {};
    const tags = opts.widget === "many2many_tags" || (meta && meta.widget === "many2many_tags");
    const ordered = meta.type === "one2many";
    return { tags: Boolean(tags), ordered: ordered };
  }
  function componentProps(name, meta, value, readonly, required, extra) {
    const options = extra || {};
    return {
      name: name == null ? "" : name,
      meta: meta || {},
      value: value == null ? "" : value,
      readonly: Boolean(readonly || (meta && (meta.readonly || meta.compute && !meta.inverse))),
      required: Boolean(required || (meta && meta.required)),
      placeholder: options.placeholder ? String(options.placeholder) : null,
      options: options,
      label: options.label ? String(options.label) : "",
      record: options.record || null,
      names: options.names || null
    };
  }
  /** Renders a field component's QWeb template; degrades to a safe input without templates. */
  function renderFieldMarkup(Widget, props) {
    const template = Widget && Widget.template;
    if (template && runtime.templates && runtime.templates[template]
        && typeof runtime.renderTemplate === "function") {
      const component = new Widget(props, null);
      const markup = runtime.renderTemplate(template, component.templateScope());
      if (typeof markup === "string") return markup;
    }
    return fallbackFieldHtml(props);
  }
  function fallbackFieldHtml(props) {
    const meta = props.meta || {};
    const options = props.options || {};
    const action = options.action
      ? ' data-action="' + escapeHtml(options.action) + '"' : "";
    const ro = props.readonly || meta.readonly ? " disabled" : "";
    const req = props.required || meta.required ? " required" : "";
    const placeholder = props.placeholder
      ? ' placeholder="' + escapeHtml(props.placeholder) + '"' : "";
    return '<input type="text" name="' + escapeHtml(props.name || "") + '"' + action
      + ' value="' + escapeHtml(props.value == null ? "" : props.value) + '"'
      + ro + req + placeholder + ">";
  }

  /**
   * Base class for QWeb field components: props describe the field, its meta
   * and optional record; templates live in addons/web/static/src/xml/web_views.xml.
   * Static html/read/write keep the historic registry API for legacy callers.
   */
  class FieldComponent extends BaseComponent {
    static get template() { return null; }
    static get autoRender() { return false; }
    static read(el) { return el.value; }
    static html(name, meta, value, readonly, required, placeholder, options) {
      const opts = options || {};
      const flag = (v) => typeof v === "string" ? v.trim().length > 0 : Boolean(v);
      let ph = null;
      if (opts.placeholder !== undefined && opts.placeholder !== null)
        ph = String(opts.placeholder);
      else if (typeof placeholder === "string" && placeholder) {
        const match = /placeholder="([^"]*)"/.exec(placeholder);
        ph = match ? match[1] : null;
      }
      const props = {
        name: name == null ? "" : name,
        meta: meta || {},
        value: value == null ? "" : value,
        readonly: flag(readonly) || Boolean(meta && meta.readonly),
        required: flag(required) || Boolean(meta && meta.required),
        placeholder: ph,
        options: opts,
        label: "",
        record: null,
        names: opts.names || null
      };
      return renderFieldMarkup(this, props);
    }
    constructor(props, env) {
      super(props, env);
      this._x2manyKey = null;
    }
    updateProps(next) {
      const prev = this.props || {};
      const merged = Object.freeze(Object.assign({}, prev, next));
      const anyChanged = Object.keys(merged).length !== Object.keys(prev).length
        || Object.keys(merged).some((key) => !Object.is(prev[key], merged[key]));
      if (anyChanged && typeof this.onWillUpdateProps === "function") {
        try {
          this.onWillUpdateProps(merged, prev);
        } catch (error) {
          if (typeof this.handleError === "function") this.handleError(error, { phase: "props" });
          else throw error;
        }
      }
      const changed = ["name", "readonly", "required", "placeholder", "label"].some(
        (key) => Boolean(next[key]) !== Boolean(prev[key]))
        || ((next.options && next.options.widget) || "")
          !== ((prev.options && prev.options.widget) || "")
        || ((next.meta && next.meta.widget) || "") !== ((prev.meta && prev.meta.widget) || "");
      this.props = merged;
      if (changed && this.mounted && this.el && typeof this.renderNow === "function")
        this.renderNow();
      return this;
    }
    get name() { return this.props.name || ""; }
    get meta() { return this.props.meta || {}; }
    get options() { return this.props.options || {}; }
    get record() { return this.props.record || null; }
    get value() { return this.record ? this.record.get(this.name) : this.props.value; }
    get readonly() { return Boolean(this.props.readonly || this.meta.readonly); }
    get required() { return Boolean(this.props.required || this.meta.required); }
    get placeholder() { return this.props.placeholder || null; }
    get label() { return this.props.label || ""; }
    get action() { return this.options.action || null; }
    get widget() { return this.options.widget || this.meta.widget || ""; }
    labelText() { return this.label + (this.required ? " *" : ""); }
    textValue() {
      const value = this.value;
      return value == null ? "" : String(value);
    }
    mountInto(container) {
      if (!container) throw new Error("mount container is required");
      if (this.mounted) return this;
      this.el = container;
      this.mounted = true;
      if (typeof this.bindEvents === "function") this.bindEvents();
      if (typeof this.bindDelegates === "function") this.bindDelegates();
      this.onMounted();
      this.renderNow();
      const reactive = window.jodooSDK && window.jodooSDK.Reactive;
      if (reactive && typeof this.effect === "function")
        this.effect(() => this.syncFromRecord());
      if (typeof this.mountChildren === "function") this.mountChildren();
      return this;
    }
    onMounted() {}
    afterRender() {}
    /** Updates derived DOM state in place; the FieldBinder syncs native controls. */
    syncFromRecord() {}
  }

  class FieldChar extends FieldComponent {
    static get template() { return "web.FieldChar"; }
    static read(el) { return el.value; }
  }
  class FieldText extends FieldComponent {
    static get template() { return "web.FieldText"; }
    static read(el) { return el.value; }
  }
  class FieldHtmlEditor extends FieldComponent {
    static get template() { return "web.FieldHtmlEditor"; }
    static read(el) { return runtime.HtmlEditor ? runtime.HtmlEditor.read(el) : el.value; }
    constructor(props, env) {
      super(props, env);
      this.editorComponent = new runtime.HtmlEditorComponent({
        name: this.name, value: this.value, placeholder: this.placeholder,
        readonly: this.readonly
      }, env);
      this.add(this.editorComponent, "editor");
    }
    updateProps(next) {
      const result = super.updateProps(next);
      if (this.editorComponent)
        this.editorComponent.updateProps({
          name: this.name, placeholder: this.placeholder, readonly: this.readonly
        });
      return result;
    }
  }
  class FieldHtml extends FieldHtmlEditor {}
  class FieldBoolean extends FieldComponent {
    static get template() { return "web.FieldBoolean"; }
    static read(el) { return el.checked; }
    checkedAttr() {
      const value = this.value;
      return value === true || value === "true" || value === 1;
    }
  }
  class FieldSelection extends FieldComponent {
    static get template() { return "web.FieldSelection"; }
    static read(el) {
      if (el.value === "" && el.options && el.options.length && el.selectedIndex < 0)
        return el.options[0].value;
      return el.value;
    }
    selectionOptions() { return selectionOptionDescriptors(this.meta, this.value); }
  }
  class FieldInteger extends FieldComponent {
    static get template() { return "web.FieldInteger"; }
    static read(el) { return el.value === "" ? null : Number(el.value); }
  }
  class FieldFloat extends FieldComponent {
    static get template() { return "web.FieldFloat"; }
    static read(el) { return el.value === "" ? null : Number(el.value); }
  }
  class FieldDate extends FieldComponent {
    static get template() { return "web.FieldDate"; }
    static read(el) { return el.value; }
    dateValue() { return String(this.value == null ? "" : this.value).slice(0, 10); }
  }
  class FieldDateTime extends FieldComponent {
    static get template() { return "web.FieldDateTime"; }
    static read(el) { return el.value; }
    dateValue() { return String(this.value == null ? "" : this.value).slice(0, 16); }
  }
  class FieldMany2one extends FieldComponent {
    static get template() { return "web.FieldMany2one"; }
    static read(el) { return el.value === "" ? null : Number(el.value); }
    get comodel() { return this.meta.comodel || ""; }
  }
  class FieldX2many extends FieldComponent {
    static get template() { return "web.FieldX2many"; }
    static read(el) { return parseIds(el.value); }
    static write(el, value, meta) { x2manyWrite(el, value, meta); }
    get comodel() { return this.meta.comodel || ""; }
    get tags() { return this.widget === "many2many_tags"; }
    get ordered() { return x2manyFlags(this.meta, this.options).ordered; }
    hiddenValue() { return JSON.stringify(parseIds(this.value)); }
    addLabel() { return "Add " + (this.meta.string || this.name); }
    labelFor(id) {
      const names = this.options.names || this.props.names;
      return names && typeof names.get === "function"
        ? (names.get(this.comodel, id) || "#" + id) : "#" + id;
    }
    rows() {
      const ids = parseIds(this.value);
      const readonly = this.readonly;
      const ordered = this.ordered;
      const tags = this.tags;
      return ids.map((id, i) => {
        const label = this.labelFor(id);
        return {
          id: id, label: label, tag: tags,
          move: !readonly && ordered,
          upDisabled: i === 0,
          downDisabled: i === ids.length - 1,
          upLabel: "Move " + label + " up",
          downLabel: "Move " + label + " down",
          remove: !readonly,
          removeLabel: "Remove " + label
        };
      });
    }
    renderKey() {
      const ids = parseIds(this.value);
      return JSON.stringify([ids, ids.map((id) => this.labelFor(id)),
        this.readonly, this.tags, this.ordered]);
    }
    afterRender() { this._x2manyKey = this.renderKey(); }
    syncFromRecord() {
      if (!this.el || !this.mounted) return;
      const key = this.renderKey();
      if (key === this._x2manyKey) return;
      this.renderNow();
    }
  }
  class FieldOne2many extends FieldX2many {}
  class FieldMany2many extends FieldX2many {}
  class FieldMonetary extends FieldFloat {
    static get template() { return "web.FieldMonetary"; }
    get symbol() { return this.meta.symbol ? String(this.meta.symbol) : ""; }
  }

  /* Default field components: one per field type, keyed by meta.type. */
  registerFieldComponent("char", FieldChar);
  registerFieldComponent("text", FieldText);
  registerFieldComponent("html", FieldHtml);
  registerFieldComponent("html_editor", FieldHtmlEditor, { supportedTypes: ["html", "text"] });
  registerFieldComponent("boolean", FieldBoolean);
  registerFieldComponent("selection", FieldSelection);
  registerFieldComponent("integer", FieldInteger);
  registerFieldComponent("float", FieldFloat);
  registerFieldComponent("date", FieldDate);
  registerFieldComponent("datetime", FieldDateTime);
  registerFieldComponent("many2one", FieldMany2one);
  registerFieldComponent("one2many", FieldOne2many);
  registerFieldComponent("many2many", FieldMany2many);
  registerFieldComponent("monetary", FieldMonetary);

  runtime.FieldComponent = FieldComponent;
  runtime.getFieldFromRegistry = getFieldFromRegistry;
  runtime.fieldClasses = {
    FieldComponent, FieldChar, FieldText, FieldHtml, FieldHtmlEditor, FieldBoolean, FieldSelection,
    FieldInteger, FieldFloat, FieldDate, FieldDateTime, FieldMany2one,
    FieldX2many, FieldOne2many, FieldMany2many, FieldMonetary
  };
  runtime.fields = {
    register: registerFieldComponent,
    get: fieldComponentForType,
    defaultComponent: defaultFieldComponent,
    getFieldFromRegistry: getFieldFromRegistry,
    isComponent: isFieldComponent,
    componentProps: componentProps,
    renderComponent: renderFieldMarkup,
    fallbackHtml: fallbackFieldHtml,
    selectionOptions: selectionOptions,
    parseIds: parseIds,
    x2manyWrite: x2manyWrite,
    x2manyFlags: x2manyFlags
  };
export { FieldComponent, getFieldFromRegistry };
