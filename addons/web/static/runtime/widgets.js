(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml || ((v) => String(v == null ? "" : v));
  const widgets = runtime.widgetRegistry;

  function register(name, widget, options) { widgets.add(name, widget, options); return runtime; }
  function actionAttr(options) {
    return options && options.action
      ? ' data-action="' + escapeHtml(options.action) + '"' : "";
  }
  function get(meta) {
    const type = meta && meta.type ? meta.type : "char";
    return widgets.find(type) || widgets.get("char");
  }
  function html(name, meta, value, readonly, required, extra) {
    const options = extra || {};
    const ro = readonly || (meta && meta.readonly) ? " disabled" : "";
    const req = required || (meta && meta.required) ? " required" : "";
    const placeholder = options.placeholder
      ? ' placeholder="' + escapeHtml(options.placeholder) + '"' : "";
    return get(meta).html(name, meta, value == null ? "" : value, ro, req, placeholder, options);
  }
  function read(el, meta) { return get(meta).read(el, meta); }
  function format(value, meta) {
    if (value === null || value === undefined || value === "") return "";
    const m = meta || {};
    if (m.type === "boolean") return value === true || value === "true" || value === 1 ? "Yes" : "No";
    if (m.type === "selection" && Array.isArray(m.selection)) {
      for (const option of m.selection)
        if (String(option[0]) === String(value)) return String(option[1] || option[0]);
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
      const entries = (meta.selection || []).map((s) =>
        '<option value="' + escapeHtml(s[0]) + '"'
        + (String(value) === String(s[0]) ? " selected" : "") + ">"
        + escapeHtml(s[1] || s[0]) + "</option>").join("");
      return '<select name="' + escapeHtml(name) + '"' + actionAttr(options)
        + ro + req + ">" + entries + "</select>";
    },
    read(el) { return el.value; }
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

  runtime.widgets = { register, get, html, read, format };
})();
