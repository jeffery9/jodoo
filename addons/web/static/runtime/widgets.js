(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml || ((v) => String(v == null ? "" : v)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;"));
  const widgets = runtime.widgetRegistry;

  function register(name, widget, options) { widgets.add(name, widget, options); return runtime; }
  function actionAttr(options) {
    return options && options.action
      ? ' data-action="' + escapeHtml(options.action) + '"' : "";
  }
  function get(meta) {
    const type = meta && meta.type ? meta.type : "char";
    const widget = meta && meta.widget ? meta.widget : "";
    return (widget ? widgets.find(widget) : null)
        || widgets.find(type) || widgets.get("char");
  }
  function html(name, meta, value, readonly, required, extra) {
    const options = extra || {};
    const effectiveMeta = options.widget && !(meta && meta.widget === options.widget)
      ? Object.assign({}, meta, { widget: options.widget }) : (meta || {});
    const ro = readonly || (meta && meta.readonly) ? " disabled" : "";
    const req = required || (meta && meta.required) ? " required" : "";
    const placeholder = options.placeholder
      ? ' placeholder="' + escapeHtml(options.placeholder) + '"' : "";
    return get(effectiveMeta).html(name, effectiveMeta, value == null ? "" : value,
      ro, req, placeholder, options);
  }
  function read(el, meta) { return get(meta).read(el, meta); }
  /** Writes a record value back into a DOM control (record -> view binding). */
  function write(el, value, meta) {
    const widget = get(meta);
    if (typeof widget.write === "function") {
      widget.write(el, value, meta);
      return;
    }
    if (el.type === "checkbox") {
      const checked = value === true || value === "true" || value === 1;
      if (el.checked !== checked) el.checked = checked;
      return;
    }
    const next = value == null ? "" : String(value);
    if (el.value !== next) el.value = next;
  }
  /** Accepts both [code, label] pairs and the server's flat selection string lists. */
  function selectionOptions(meta) {
    return (meta && Array.isArray(meta.selection) ? meta.selection : []).map((s) =>
      Array.isArray(s) ? [s[0], s[1] || s[0]] : [s, s]);
  }
  function format(value, meta) {
    if (value === null || value === undefined || value === "") return "";
    const m = meta || {};
    if (m.type === "boolean") return value === true || value === "true" || value === 1 ? "Yes" : "No";
    if (m.type === "selection") {
      for (const [code, label] of selectionOptions(m))
        if (String(code) === String(value)) return String(label);
    }
    return String(value);
  }

  register("char", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="text" name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ' value="' + escapeHtml(value) + '"' + ro + req + placeholder + ">";
    },
    read(el) { return el.value; }
  });
  register("text", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<textarea name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ro + req + placeholder + ">" + escapeHtml(value) + "</textarea>";
    },
    read(el) { return el.value; }
  });
  register("html", {
    html(name, meta, value, ro, req, placeholder, options) {
      return widgets.get("text").html(name, meta, value, ro, req, placeholder, options);
    },
    read(el) { return el.value; }
  });
  register("boolean", {
    html(name, meta, value, ro, req, placeholder, options) {
      const checked = value === true || value === "true" || value === 1;
      return '<input type="checkbox" name="' + escapeHtml(name) + '"' + actionAttr(options)
        + (checked ? " checked" : "") + ro + ">";
    },
    read(el) { return el.checked; }
  });
  register("selection", {
    html(name, meta, value, ro, req, placeholder, options) {
      const pairs = selectionOptions(meta);
      const matched = pairs.some(([code]) => String(value) === String(code));
      const entries = pairs.map(([code, label], i) =>
        '<option value="' + escapeHtml(code) + '"'
        + (matched ? (String(value) === String(code) ? " selected" : "")
          : (i === 0 ? " selected" : "")) + ">"
        + escapeHtml(label) + "</option>").join("");
      return '<select name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ro + req + ">" + entries + "</select>";
    },
    read(el) {
      if (el.value === "" && el.options && el.options.length && el.selectedIndex < 0)
        return el.options[0].value;
      return el.value;
    }
  });
  register("integer", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="number" step="1" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="' + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  register("float", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="number" step="any" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="' + escapeHtml(value) + '"' + ro + req + ">";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  register("date", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="date" name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ' value="' + escapeHtml(String(value == null ? "" : value).slice(0, 10)) + '"'
        + ro + req + ">";
    },
    read(el) { return el.value; }
  });
  register("datetime", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="datetime-local" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="'
        + escapeHtml(String(value == null ? "" : value).slice(0, 16)) + '"' + ro + req + ">";
    },
    read(el) { return el.value; }
  });
  register("many2one", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<select name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ' data-relational="' + escapeHtml(meta.comodel || "") + '"' + ro
        + req + '><option value="">None</option></select>';
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });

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

  /** Odoo x2many inline list: labelled rows, add-line selector and remove buttons. */
  function x2manyHtml(name, meta, value, ro, req, placeholder, options) {
    const opts = options || {};
    const ids = parseIds(value);
    const names = opts.names;
    const comodel = meta.comodel || "";
    const label = (id) => names && typeof names.get === "function"
      ? (names.get(comodel, id) || "#" + id) : "#" + id;
    const field = escapeHtml(name);
    const tags = opts.widget === "many2many_tags";
    const ordered = meta.type === "one2many";
    const rows = ids.map((id, i) => '<li class="o_x2many_row' + (tags ? " o_tag" : "") + '" data-id="' + id + '">'
      + (!ro && ordered
        ? '<span class="o_x2many_handle">'
          + '<button type="button" class="o_x2many_move" data-action="x2many-move"'
          + ' data-direction="up" data-field="' + field + '" data-id="' + id + '"'
          + (i === 0 ? " disabled" : "")
          + ' aria-label="Move ' + escapeHtml(label(id)) + ' up">\u25B2</button>'
          + '<button type="button" class="o_x2many_move" data-action="x2many-move"'
          + ' data-direction="down" data-field="' + field + '" data-id="' + id + '"'
          + (i === ids.length - 1 ? " disabled" : "")
          + ' aria-label="Move ' + escapeHtml(label(id)) + ' down">\u25BC</button>'
          + "</span>"
        : "")
      + '<span class="o_x2many_label">' + escapeHtml(label(id)) + "</span>"
      + (ro ? "" : '<button type="button" class="o_x2many_remove"'
        + ' data-action="x2many-remove" data-field="' + field + '" data-id="' + id + '"'
        + ' aria-label="Remove ' + escapeHtml(label(id)) + '">\u00d7</button>')
      + "</li>").join("");
    const add = ro ? "" : '<select class="o_x2many_add" data-action="x2many-add"'
      + ' data-field="' + field + '" data-comodel="' + escapeHtml(comodel) + '"'
      + ' aria-label="Add ' + escapeHtml(meta.string || name) + '">'
      + '<option value="">Add line...</option></select>';
    return '<div class="o_x2many' + (tags ? " o_x2many_tags" : "") + '" data-x2many="' + field + '"'
      + ' data-comodel="' + escapeHtml(comodel) + '"><ul class="o_x2many_list">'
      + rows + "</ul>" + add
      + '<input type="hidden" name="' + field + '" data-action="field-change"'
      + ' value="' + escapeHtml(JSON.stringify(ids)) + '"></div>';
  }
  const x2manyWrite = (el, value) => {
    const next = JSON.stringify(parseIds(value));
    if (el.value !== next) el.value = next;
  };
  register("one2many", { html: x2manyHtml, read: (el) => parseIds(el.value), write: x2manyWrite });
  register("many2many", { html: x2manyHtml, read: (el) => parseIds(el.value), write: x2manyWrite });
  register("many2many_tags", { html: x2manyHtml, read: (el) => parseIds(el.value), write: x2manyWrite });

  /** Odoo boolean_toggle switch widget. */
  register("boolean_toggle", {
    html(name, meta, value, ro, req, placeholder, options) {
      const checked = value === true || value === "true" || value === 1;
      return '<label class="o_boolean_toggle' + (ro ? " disabled" : "") + '">'
        + '<input type="checkbox" name="' + escapeHtml(name) + '"' + actionAttr(options)
        + (checked ? " checked" : "") + ro + '>'
        + '<span class="o_switch" aria-hidden="true"></span></label>';
    },
    read(el) { return el.checked; }
  });

  /** Odoo star priority widget backed by a bounded integer value. */
  register("priority", {
    html(name, meta, value, ro, req, placeholder, options) {
      const max = Math.max(1, Math.min(10, Number(meta.priority) || 4));
      const current = Math.max(0, Math.min(max, Number(value) || 0));
      let stars = "";
      for (let i = 1; i <= max; i++)
        stars += '<button type="button" class="o_priority_star'
          + (i <= current ? " active" : "") + '" data-action="priority-set" data-field="'
          + escapeHtml(name) + '" data-value="' + i + '"' + (ro ? " disabled" : "")
          + ' aria-label="Priority ' + i + '" aria-pressed="'
          + (i <= current ? "true" : "false") + '">\u2605</button>';
      return '<div class="o_priority" data-priority="' + escapeHtml(name) + '">' + stars
        + '<input type="hidden" name="' + escapeHtml(name) + '" data-action="field-change"'
        + ' value="' + current + '"></div>';
    },
    read(el) { return Number(el.value) || 0; }
  });

  /** Odoo 12-color integer palette picker widget. */
  const COLOR_PALETTE = ["#FFFFFF", "#F0B429", "#E86F51", "#F18EAA", "#B45AAF", "#8C75D2",
    "#5C8DD6", "#4FB3A3", "#58B96C", "#A2B86B", "#8D6E63", "#7C7B7A"];
  register("color", {
    html(name, meta, value, ro, req, placeholder, options) {
      const current = Math.max(0, Math.min(COLOR_PALETTE.length - 1, Number(value) || 0));
      let dots = "";
      for (let i = 0; i < COLOR_PALETTE.length; i++)
        dots += '<button type="button" class="o_color_dot' + (i === current ? " active" : "") + '"'
          + ' data-action="color-set" data-field="' + escapeHtml(name) + '" data-value="' + i + '"'
          + ' style="background:' + COLOR_PALETTE[i] + '"' + (ro ? " disabled" : "")
          + ' aria-label="Color ' + i + '" aria-pressed="'
          + (i === current ? "true" : "false") + '"></button>';
      return '<div class="o_color_picker" data-color="' + escapeHtml(name) + '">' + dots
        + '<input type="hidden" name="' + escapeHtml(name) + '" data-action="field-change"'
        + ' value="' + current + '"></div>';
    },
    read(el) { return Number(el.value) || 0; }
  });

  register("monetary", {
    html(name, meta, value, ro, req, placeholder, options) {
      const symbol = meta && meta.symbol ? String(meta.symbol) : "";
      return '<div class="o_field_monetary">'
        + (symbol ? '<span class="o_currency_symbol">' + escapeHtml(symbol) + "</span>" : "")
        + '<input type="number" step="any" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="' + escapeHtml(value) + '"' + ro + req + placeholder + ">"
        + "</div>";
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  register("percentage", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<div class="o_field_percentage">'
        + '<input type="number" step="any" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="' + escapeHtml(value) + '"' + ro + req + placeholder + ">"
        + '<span class="o_percentage_symbol" aria-hidden="true">%</span></div>';
    },
    read(el) { return el.value === "" ? null : Number(el.value); }
  });
  register("email", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="email" class="o_field_email" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="' + escapeHtml(value) + '"' + ro + req + placeholder + ">";
    },
    read(el) { return el.value; }
  });
  register("phone", {
    html(name, meta, value, ro, req, placeholder, options) {
      return '<input type="tel" class="o_field_phone" name="' + escapeHtml(name) + '"'
        + actionAttr(options) + ' value="' + escapeHtml(value) + '"' + ro + req + placeholder + ">";
    },
    read(el) { return el.value; }
  });

  /** Only http(s) and same-origin relative URLs are rendered as clickable links. */
  function safeHttpUrl(raw) {
    const value = String(raw == null ? "" : raw).trim();
    if (/^https?:\/\//i.test(value) || /^\/(?!\/)/.test(value)) return value;
    return "";
  }
  register("url", {
    html(name, meta, value, ro, req, placeholder, options) {
      const href = safeHttpUrl(value);
      return '<div class="o_field_url">'
        + '<input type="text" name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ' value="' + escapeHtml(value) + '"' + ro + req + placeholder + ">"
        + (href ? '<a class="o_field_url_link" href="' + escapeHtml(href)
          + '" target="_blank" rel="noopener noreferrer">Open link</a>' : "") + "</div>";
    },
    read(el) { return el.value; }
  });

  /** Only same-origin /web/content and /web/image attachment URLs render as images. */
  function safeImageUrl(raw) {
    const value = String(raw == null ? "" : raw).trim();
    return /^\/web\/(content|image)\/[A-Za-z0-9_=.-]+$/.test(value) ? value : "";
  }
  register("image", {
    html(name, meta, value, ro, req, placeholder, options) {
      const src = safeImageUrl(value);
      return '<div class="o_field_image">'
        + (src ? '<img src="' + escapeHtml(src) + '" alt="' + escapeHtml((meta && meta.string) || name) + '">'
          : '<span class="o_image_empty" aria-hidden="true">\u25A3</span>')
        + '<input type="hidden" name="' + escapeHtml(name) + '" data-action="field-change"'
        + ' value="' + escapeHtml(value) + '"></div>';
    },
    read(el) { return el.value; }
  });

  /* --- OWCS §13.1 field_format_registry: canonical formatter exports and 22 keys --- */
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
  function fixed(value, digits) {
    return num(value).toFixed(Math.max(0, Math.min(10, Number(digits) || 2)));
  }

  formatters.extractOptions = extractOptions;
  formatters.formatBinary = (v) => isEmpty(v) ? ""
    : (typeof v === "string" ? v : "[binary " + (v.size || 0) + " bytes]");
  formatters.formatBoolean = (v) => v === true || v === "true" || v === 1 ? "Yes" : "No";
  formatters.formatChar = (v) => isEmpty(v) ? "" : String(v);
  formatters.formatText = formatters.formatChar;
  formatters.formatHtml = formatters.formatChar;
  formatters.formatDate = (v) => isEmpty(v) ? "" : String(v).slice(0, 10);
  formatters.formatDateTime = (v) => isEmpty(v) ? "" : String(v).slice(0, 16).replace("T", " ");
  formatters.formatInteger = (v) => isEmpty(v) ? "" : String(Math.trunc(num(v)));
  formatters.formatFloat = (v, meta, opts) => isEmpty(v) ? ""
    : fixed(v, opts && opts.digits !== undefined ? opts.digits : (meta && meta.digits ? meta.digits[1] : 2));
  formatters.formatFloatFactor = (v, meta, opts) => isEmpty(v) ? ""
    : fixed(num(v) * (opts && opts.factor ? Number(opts.factor) : 1), 2);
  formatters.formatDuration = (v) => {
    if (isEmpty(v)) return "";
    const total = Math.round(num(v) * 60);
    const sign = total < 0 ? "-" : "";
    const abs = Math.abs(total);
    return sign + Math.floor(abs / 60) + ":" + String(abs % 60).padStart(2, "0");
  };
  formatters.formatFloatTime = formatters.formatDuration;
  formatters.formatSelection = (v, meta) => {
    if (isEmpty(v)) return "";
    for (const [code, label] of selectionOptions(meta))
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
  formatters.formatPercentage = (v) => isEmpty(v) ? "" : fixed(num(v) * 100, 1) + "%";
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

  format = function format(value, meta) {
    if (value === null || value === undefined || value === "") return "";
    const m = meta || {};
    const formatter = runtime.formatterRegistry.find(m.type);
    if (typeof formatter === "function") return formatter(value, m, extractOptions(meta));
    return String(value);
  };

  runtime.formatters = formatters;
  runtime.widgets = { register, get, html, read, write, format };
})();
