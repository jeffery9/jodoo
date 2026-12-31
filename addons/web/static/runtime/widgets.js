(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml || ((v) => String(v == null ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;"));
  const widgets = runtime.widgetRegistry;
  const fieldsApi = runtime.fields;
  const {
    FieldChar, FieldBoolean, FieldInteger, FieldFloat, FieldMany2many, FieldMonetary
  } = runtime.fieldClasses || {};

  /** Widgets force a different component behavior/appearance for a field. */
  function registerWidget(name, widget, options) {
    widgets.add(name, widget, options);
    return runtime;
  }
  /** Legacy registration entry point for field widgets. */
  function register(name, widget, options) { return registerWidget(name, widget, options); }
  /** Compatibility alias delegating default field component registration to fields.js. */
  function registerFieldComponent(name, component, options) {
    return fieldsApi.register(name, component, options);
  }
  /**
   * Resolves the component for a field through the Odoo 20 prefix chain on the
   * unified `fields` registry, keeping the legacy plain-object fallback.
   */
  function get(meta) {
    const type = meta && meta.type ? String(meta.type) : "char";
    const viewType = meta && (meta.viewType || meta.view)
      ? String(meta.viewType || meta.view) : "";
    const jsClass = meta && meta.jsClass ? String(meta.jsClass) : "";
    const resolved = fieldsApi.getFieldFromRegistry(type,
      meta && meta.widget ? String(meta.widget) : null,
      viewType, jsClass, meta && meta.component ? String(meta.component) : null);
    if (resolved && resolved.component) return resolved.component;
    const base = fieldsApi.get(type);
    if (base) return base;
    // Legacy field types registered directly as plain widget objects.
    const legacy = widgets && typeof widgets.find === "function" ? widgets.find(type) : null;
    if (legacy && !fieldsApi.isComponent(legacy)) return legacy;
    return fieldsApi.defaultComponent(type) || legacy || null;
  }
  function component(meta) {
    const widget = get(meta);
    return widget && fieldsApi.isComponent(widget) ? widget : null;
  }
  function html(name, meta, value, readonly, required, extra) {
    const options = extra || {};
    const effectiveMeta = options.widget && !(meta && (meta.component || meta.widget) === options.widget)
      ? Object.assign({}, meta, { widget: options.widget, component: options.widget }) : (meta || {});
    const widget = get(effectiveMeta);
    const props = fieldsApi.componentProps(name, effectiveMeta, value, readonly, required, options);
    if (widget && fieldsApi.isComponent(widget))
      return fieldsApi.renderComponent(widget, props);
    if (widget && typeof widget.html === "function") {
      const ro = readonly || (meta && meta.readonly) ? " disabled" : "";
      const req = required || (meta && meta.required) ? " required" : "";
      const placeholder = options.placeholder
        ? ' placeholder="' + escapeHtml(options.placeholder) + '"' : "";
      return widget.html(name, effectiveMeta, value == null ? "" : value,
        ro, req, placeholder, options);
    }
    return fieldsApi.fallbackHtml(props);
  }
  function read(el, meta) {
    const widget = get(meta);
    if (widget && typeof widget.read === "function") return widget.read(el, meta);
    if (runtime.HtmlEditor && (el.isContentEditable || el.getAttribute("contenteditable") === "true"))
      return runtime.HtmlEditor.read(el, meta);
    return el.value;
  }
  /** Writes a record value back into a DOM control (record -> view binding). */
  function write(el, value, meta) {
    const widget = get(meta);
    if (widget && typeof widget.write === "function") {
      widget.write(el, value, meta);
      return;
    }
    if (runtime.HtmlEditor && runtime.HtmlEditor.write(el, value, meta)) return;
    if (el.type === "checkbox") {
      const checked = value === true || value === "true" || value === 1;
      if (el.checked !== checked) el.checked = checked;
      return;
    }
    const next = value == null ? "" : String(value);
    if (el.value !== next) el.value = next;
  }

  /** Only http(s) and same-origin relative URLs are rendered as clickable links. */
  function safeHttpUrl(raw) {
    const value = String(raw == null ? "" : raw).trim();
    if (/^https?:\/\//i.test(value) || /^\/(?!\/)/.test(value)) return value;
    return "";
  }
  /** Only same-origin /web/content and /web/image attachment URLs render as images. */
  function safeImageUrl(raw) {
    const value = String(raw == null ? "" : raw).trim();
    return /^\/web\/(content|image)\/[A-Za-z0-9_=.-]+$/.test(value) ? value : "";
  }

  class FieldMany2manyTags extends FieldMany2many {
    get tags() { return true; }
  }
  class FieldBooleanToggle extends FieldBoolean {
    static get template() { return "web.FieldBooleanToggle"; }
    toggleClass() { return "o_boolean_toggle" + (this.readonly ? " disabled" : ""); }
  }
  class FieldPriority extends FieldInteger {
    static get template() { return "web.FieldPriority"; }
    static read(el) { return Number(el.value) || 0; }
    maxStars() { return Math.max(1, Math.min(10, Number(this.meta.priority) || 4)); }
    currentStar() {
      return Math.max(0, Math.min(this.maxStars(), Number(this.value) || 0));
    }
    stars() {
      const max = this.maxStars();
      const current = this.currentStar();
      const out = [];
      for (let i = 1; i <= max; i++)
        out.push({
          value: i, active: i <= current,
          pressed: i <= current ? "true" : "false",
          disabled: this.readonly, ariaLabel: "Priority " + i
        });
      return out;
    }
    syncFromRecord() {
      if (!this.el || !this.mounted) return;
      const current = this.currentStar();
      const hidden = this.el.querySelector('input[type="hidden"][name]');
      if (hidden && hidden.value !== String(current)) hidden.value = String(current);
      const stars = this.el.querySelectorAll(".o_priority_star");
      for (let i = 0; i < stars.length; i++) {
        const active = (i + 1) <= current;
        stars[i].classList.toggle("active", active);
        stars[i].setAttribute("aria-pressed", active ? "true" : "false");
      }
    }
  }
  /** Odoo 12-color integer palette picker widget. */
  const COLOR_PALETTE = ["#FFFFFF", "#F0B429", "#E86F51", "#F18EAA", "#B45AAF", "#8C75D2",
    "#5C8DD6", "#4FB3A3", "#58B96C", "#A2B86B", "#8D6E63", "#7C7B7A"];
  class FieldColor extends FieldInteger {
    static get template() { return "web.FieldColor"; }
    static read(el) { return Number(el.value) || 0; }
    currentColor() {
      return Math.max(0, Math.min(COLOR_PALETTE.length - 1, Number(this.value) || 0));
    }
    dots() {
      const current = this.currentColor();
      const out = [];
      for (let i = 0; i < COLOR_PALETTE.length; i++)
        out.push({
          value: i, active: i === current,
          pressed: i === current ? "true" : "false",
          disabled: this.readonly, ariaLabel: "Color " + i
        });
      return out;
    }
    syncFromRecord() {
      if (!this.el || !this.mounted) return;
      const current = this.currentColor();
      const hidden = this.el.querySelector('input[type="hidden"][name]');
      if (hidden && hidden.value !== String(current)) hidden.value = String(current);
      const dots = this.el.querySelectorAll(".o_color_dot");
      for (let i = 0; i < dots.length; i++) {
        const active = i === current;
        dots[i].classList.toggle("active", active);
        dots[i].setAttribute("aria-pressed", active ? "true" : "false");
      }
    }
  }
  class FieldPercentage extends FieldFloat {
    static get template() { return "web.FieldPercentage"; }
  }
  class FieldEmail extends FieldChar {
    static get template() { return "web.FieldEmail"; }
  }
  class FieldPhone extends FieldChar {
    static get template() { return "web.FieldPhone"; }
  }
  class FieldUrl extends FieldChar {
    static get template() { return "web.FieldUrl"; }
    safeHref() { return safeHttpUrl(this.value); }
    syncFromRecord() {
      if (!this.el || !this.mounted) return;
      const href = safeHttpUrl(this.value);
      const box = this.el.querySelector(".o_field_url") || this.el;
      const link = box.querySelector(".o_field_url_link");
      if (!href) {
        if (link && link.parentNode) link.parentNode.removeChild(link);
        return;
      }
      if (link) {
        if (link.getAttribute("href") !== href) link.setAttribute("href", href);
        return;
      }
      const control = box.querySelector("[name]");
      const anchor = runtime.dom.create("a",
        { class: "o_field_url_link", href: href, target: "_blank", rel: "noopener noreferrer" },
        "Open link");
      if (control && control.parentNode) control.parentNode.insertBefore(anchor, control.nextSibling);
      else box.appendChild(anchor);
    }
  }
  class FieldImage extends FieldChar {
    static get template() { return "web.FieldImage"; }
    imageSrc() { return safeImageUrl(this.value); }
    imageAlt() { return (this.meta && this.meta.string) || this.name; }
  }

  /* Widgets force a different component behavior and appearance for a field. */
  registerWidget("many2many_tags", FieldMany2manyTags);
  registerWidget("boolean_toggle", FieldBooleanToggle);
  registerWidget("priority", FieldPriority);
  registerWidget("color", FieldColor);
  registerWidget("monetary", FieldMonetary);
  registerWidget("percentage", FieldPercentage);
  registerWidget("email", FieldEmail);
  registerWidget("phone", FieldPhone);
  registerWidget("url", FieldUrl);
  registerWidget("image", FieldImage);

  /* --- OWS §13.1 field_format_registry: canonical formatter exports and 22 keys --- */
  const formatters = Object.create(null);

  function isEmpty(value) { return value === null || value === undefined || value === ""; }
  function extractOptions(spec) {
    const s = spec || {};
    return Object.assign({}, s.options || {}, s.attrs || {});
  }
  function num(value) {
    const n = Number(value);
    return Number.isFinite(n) ? n : 0;
  }
  function decimal() {
    const sdk = window.jodooSDK;
    return sdk && sdk.Decimal ? sdk.Decimal : null;
  }
  function fixed(value, digits) {
    const d = Math.max(0, Math.min(10, Number(digits) || 2));
    const dec = decimal();
    return dec ? dec.format(value, d) : "";
  }

  formatters.extractOptions = extractOptions;
  formatters.formatBinary = (v) => isEmpty(v) ? ""
    : (typeof v === "string" ? v : "[binary " + (v.size || 0) + " bytes]");
  formatters.formatBoolean = () => "";
  formatters.formatChar = (v) => isEmpty(v) ? "" : String(v);
  formatters.formatText = formatters.formatChar;
  formatters.formatHtml = formatters.formatChar;
  formatters.formatDate = (v) => isEmpty(v) ? "" : String(v).slice(0, 10);
  formatters.formatDateTime = (v) => isEmpty(v) ? "" : String(v).slice(0, 16).replace("T", " ");
  formatters.formatInteger = (v) => isEmpty(v) ? "" : String(Math.trunc(num(v)));
  formatters.formatFloat = (v, meta, opts) => isEmpty(v) ? ""
    : fixed(v, opts && opts.digits !== undefined ? opts.digits : (meta && meta.digits ? meta.digits[1] : 2));
  formatters.formatFloatFactor = (v, meta, opts) => {
    if (isEmpty(v)) return "";
    const factor = opts && opts.factor ? Number(opts.factor) : 1;
    const dec = decimal();
    return fixed(dec ? dec.multiply(v, factor) : "", 2);
  };
  formatters.formatDuration = (v) => {
    if (isEmpty(v)) return "";
    const dec = decimal();
    if (!dec) return "";
    const total = Number(dec.format(dec.multiply(v, 60), 0));
    const sign = total < 0 ? "-" : "";
    const abs = Math.abs(total);
    return sign + Math.floor(abs / 60) + ":" + String(abs % 60).padStart(2, "0");
  };
  formatters.formatFloatTime = (v, meta, opts) => formatters.formatDuration(v, meta, opts);
  formatters.formatSelection = (v, meta) => {
    if (isEmpty(v)) return "";
    for (const [code, label] of fieldsApi.selectionOptions(meta))
      if (String(code) === String(v)) return String(label);
    return String(v);
  };
  formatters.formatMany2one = (v) => {
    if (isEmpty(v)) return "";
    if (!Array.isArray(v)) return String(v);
    const label = !isEmpty(v[1]) ? v[1] : (!isEmpty(v[0]) ? v[0] : "");
    return String(label);
  };
  formatters.formatX2many = (v) => isEmpty(v) ? ""
    : (Array.isArray(v) ? String(v.length) : String(v));
  formatters.formatMonetary = (v, meta, opts) => isEmpty(v) ? ""
    : (opts && opts.symbol ? opts.symbol : "") + formatters.formatFloat(v, meta, opts);
  formatters.formatPercentage = (v) => {
    if (isEmpty(v)) return "";
    const dec = decimal();
    const scaled = dec ? dec.multiply(v, 100) : "";
    return fixed(scaled, 1) + "%";
  };
  formatters.formatReference = (v) => isEmpty(v) ? ""
    : (Array.isArray(v) ? String(v[1] || "") : String(v));
  formatters.formatMany2oneReference = (v) => isEmpty(v) ? "" : String(v);
  formatters.formatJson = (v) => isEmpty(v) ? ""
    : (typeof v === "string" ? v : JSON.stringify(v));
  formatters.formatProperties = formatters.formatJson;

  const FORMATTER_KEYS = {
    binary: formatters.formatBinary, boolean: formatters.formatBoolean,
    char: formatters.formatChar, date: formatters.formatDate,
    datetime: formatters.formatDateTime, float: formatters.formatFloat,
    float_factor: formatters.formatFloatFactor, float_time: formatters.formatFloatTime,
    html: formatters.formatHtml, integer: formatters.formatInteger,
    json: formatters.formatJson, many2one: formatters.formatMany2one,
    many2one_reference: formatters.formatMany2oneReference,
    one2many: formatters.formatX2many, many2many: formatters.formatX2many,
    monetary: formatters.formatMonetary, percentage: formatters.formatPercentage,
    properties: formatters.formatProperties,
    properties_definition: formatters.formatProperties,
    reference: formatters.formatReference, selection: formatters.formatSelection,
    text: formatters.formatText
  };
  for (const [key, fn] of Object.entries(FORMATTER_KEYS))
    runtime.formatterRegistry.add(key, fn, { force: true });

  function format(value, meta) {
    if (value === null || value === undefined || value === "") return "";
    const m = meta || {};
    const formatter = runtime.formatterRegistry.find(m.type);
    if (typeof formatter === "function") return formatter(value, m, extractOptions(meta));
    return String(value);
  }

  runtime.formatters = formatters;
  runtime.widgets = {
    register, registerWidget, registerFieldComponent, get, html, read, write,
    format, component
  };
})();
