import { Component } from "./component.js";


const runtime = globalThis.jodooRuntime = globalThis.jodooRuntime || {};
  const escapeHtml = runtime.escapeHtml || ((value) => String(value == null ? "" : value)
    .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;").replace(/'/g, "&#39;"));

  const HTML_ALLOWED = new Set(["a", "b", "strong", "i", "em", "u", "s", "del", "ins",
    "code", "pre", "p", "br", "hr", "ul", "ol", "li", "blockquote", "span", "div",
    "h1", "h2", "h3", "h4", "h5", "h6"]);
  const HTML_VOID = new Set(["br", "hr"]);
  const HTML_SKIP = new Set(["script", "style", "iframe", "object", "embed",
    "template", "noscript", "textarea", "title", "svg", "math"]);

  function decodeHtmlEntities(text) {
    return String(text == null ? "" : text).replace(
      /&(#x[0-9a-f]+|#\d+|[a-z][a-z0-9]*);/gi, (all, name) => {
        if (name[0] === "#") {
          const code = name[1] === "x" || name[1] === "X"
            ? parseInt(name.slice(2), 16) : parseInt(name.slice(1), 10);
          return Number.isFinite(code) && code > 0 && code <= 0x10FFFF
            ? String.fromCodePoint(code) : "";
        }
        const lower = name.toLowerCase();
        if (lower === "amp") return "&";
        if (lower === "lt") return "<";
        if (lower === "gt") return ">";
        if (lower === "quot") return '"';
        if (lower === "apos") return "'";
        if (lower === "nbsp") return "\u00A0";
        return all;
      });
  }

  /** Only safe link protocols and same-origin relative paths survive. */
  function safeHref(value) {
    const href = decodeHtmlEntities(value).trim();
    if (!href) return "";
    const compact = href.replace(/[\u0000-\u0020\u007F]+/g, "");
    if (!compact) return "";
    if (/^(?:javascript|vbscript|data|file|blob):/i.test(compact)) return "";
    if (/^[a-z][a-z0-9+.-]*:/i.test(compact))
      return /^(?:https?:|mailto:|tel:)/i.test(compact) ? href : "";
    if (compact.startsWith("//")) return "";
    return href;
  }

  function tagAttr(rawTag, name) {
    const pattern = new RegExp("(?:^|\\s)" + name
      + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'=<>`]+))", "i");
    const match = pattern.exec(rawTag);
    if (!match) return "";
    return match[1] !== undefined ? match[1] : (match[2] !== undefined ? match[2] : (match[3] || ""));
  }

  /** Allowlist HTML sanitizer shared by every HTML editor and rich text field. */
  function sanitizeHtml(raw) {
    const input = String(raw == null ? "" : raw);
    if (!input) return "";
    let out = "";
    const stack = [];
    let i = 0;
    while (i < input.length) {
      const lt = input.indexOf("<", i);
      if (lt < 0) {
        out += escapeHtml(decodeHtmlEntities(input.slice(i)));
        break;
      }
      if (lt > i) out += escapeHtml(decodeHtmlEntities(input.slice(i, lt)));
      if (input.startsWith("<!--", lt)) {
        const end = input.indexOf("-->", lt + 4);
        i = end < 0 ? input.length : end + 3;
        continue;
      }
      if (input.startsWith("<!", lt) || input.startsWith("<?", lt)) {
        const end = input.indexOf(">", lt + 2);
        i = end < 0 ? input.length : end + 1;
        continue;
      }
      const next = input[lt + 1] || "";
      if (next !== "/" && !/[a-zA-Z]/.test(next)) {
        out += "&lt;";
        i = lt + 1;
        continue;
      }
      let end = lt + 1;
      let quote = "";
      for (; end < input.length; end++) {
        const ch = input[end];
        if (quote) {
          if (ch === quote) quote = "";
        } else if (ch === '"' || ch === "'") quote = ch;
        else if (ch === ">") break;
      }
      if (end >= input.length) {
        out += escapeHtml(decodeHtmlEntities(input.slice(lt)));
        break;
      }
      const rawTag = input.slice(lt + 1, end);
      i = end + 1;
      const closing = rawTag.startsWith("/");
      const inner = closing ? rawTag.slice(1).trim() : rawTag.trim();
      const match = /^([a-zA-Z][a-zA-Z0-9:-]*)/.exec(inner);
      if (!match) {
        out += "&lt;";
        i = lt + 1;
        continue;
      }
      const tag = match[1].toLowerCase();
      const selfClosing = /\/\s*$/.test(inner);
      if (HTML_SKIP.has(tag)) {
        if (!closing && !selfClosing) {
          const rest = input.slice(i);
          const closeRe = new RegExp("<\\/\\s*" + tag + "\\b[^>]*>", "i");
          const found = closeRe.exec(rest);
          if (found) i += found.index + found[0].length;
          else i = input.length;
        }
        continue;
      }
      if (!HTML_ALLOWED.has(tag)) continue;
      if (closing) {
        const at = stack.lastIndexOf(tag);
        if (at >= 0) {
          while (stack.length > at) out += "</" + stack.pop() + ">";
        }
        continue;
      }
      if (tag === "a") {
        const href = safeHref(tagAttr(inner, "href"));
        const title = decodeHtmlEntities(tagAttr(inner, "title")).trim();
        let attrs = "";
        if (href) attrs += ' href="' + escapeHtml(href) + '"';
        if (title) attrs += ' title="' + escapeHtml(title) + '"';
        if (/^https?:/i.test(href)) attrs += ' target="_blank" rel="noopener noreferrer"';
        out += "<a" + attrs + ">";
      } else {
        out += "<" + tag + ">";
      }
      if (!selfClosing && !HTML_VOID.has(tag)) stack.push(tag);
    }
    while (stack.length) out += "</" + stack.pop() + ">";
    return out;
  }

  function composerLinkHtml(existing, href) {
    const label = escapeHtml(href);
    return sanitizeHtml(String(existing || "") + ' <a href="'
      + escapeHtml(href) + '">' + label + "</a>");
  }

  function contentField(el) {
    return el && (el.isContentEditable || el.getAttribute("contenteditable") === "true")
      ? el : null;
  }

  /**
   * Reusable rich HTML editor controller. A component owns the QWeb template
   * (web.HtmlEditorBody / web.HtmlEditorToolbar) and delegates two actions to
   * this helper, so chatter composers and HTML fields share one implementation.
   */
  class HtmlEditor {
    constructor(owner, options) {
      this.owner = owner;
      this.options = options || {};
      if (owner && Array.isArray(owner.events) && owner.events.indexOf("mousedown") < 0)
        owner.events = owner.events.concat("mousedown");
    }

    get bodyAction() { return this.options.bodyAction || "html-editor-body"; }
    get formatAction() { return this.options.formatAction || "html-editor-format"; }

    field() {
      const root = this.owner && this.owner.el;
      return root ? root.querySelector("[data-action='" + this.bodyAction + "']") : null;
    }

    value() {
      const field = this.field();
      if (!field) return "";
      const editable = contentField(field);
      const raw = editable
        ? String(field.innerHTML == null ? "" : field.innerHTML)
        : String(field.value == null ? "" : field.value);
      return sanitizeHtml(raw).trim();
    }

    clear() {
      const field = this.field();
      if (!field) return;
      if (contentField(field)) field.innerHTML = "";
      else field.value = "";
    }

    applyFormat(command) {
      const field = this.field();
      if (!field) return;
      if (command === "createLink") {
        const root = this.owner && this.owner.el;
        const input = root && root.querySelector("[name='link_url']");
        const href = safeHref(input ? input.value : "");
        if (!/^(?:https?:|mailto:|tel:)/i.test(href)) return;
        if (typeof document.execCommand === "function") {
          if (typeof field.focus === "function") field.focus();
          document.execCommand("createLink", false, href);
        } else {
          field.innerHTML = composerLinkHtml(String(field.innerHTML || ""), href);
        }
        if (input) input.value = "";
        return;
      }
      if (typeof document.execCommand === "function") {
        if (typeof field.focus === "function") field.focus();
        document.execCommand(command, false, null);
        return;
      }
      const wrap = { bold: "b", italic: "i", underline: "u",
        insertUnorderedList: "ul" }[command];
      if (wrap) {
        const content = String(field.innerHTML || "");
        field.innerHTML = sanitizeHtml("<" + wrap + ">" + content + "</" + wrap + ">");
      }
    }

    /** Returns true when the action belongs to this editor. */
    handleAction(action, event, target) {
      if (action !== this.formatAction) return false;
      if (event && event.type === "mousedown") {
        if (event.preventDefault) event.preventDefault();
        return true;
      }
      this.applyFormat(target.dataset.format);
      return true;
    }

    /** Preserves the live HTML draft while the owner re-renders its template. */
    withDraft(callback) {
      const owner = this.owner;
      const draft = owner && owner.mounted ? this.value() : "";
      const result = callback();
      const field = this.field();
      if (draft && contentField(field)) field.innerHTML = draft;
      return result;
    }

    /** Reads a contenteditable field for legacy widget bindings. */
    static read(el, meta) {
      return contentField(el) ? sanitizeHtml(el.innerHTML).trim() : el.value;
    }

    /** Writes sanitized HTML into a contenteditable field for legacy widget bindings. */
    static write(el, value, meta) {
      if (!contentField(el)) return false;
      const next = sanitizeHtml(value);
      if (el.innerHTML !== next) el.innerHTML = next;
      return true;
    }
  }

  /**
   * First-class QWeb HTML editor component. Consumers mount it into a
   * [data-slot] host and optionally add child components into editor-actions.
   */
  class HtmlEditorComponent extends Component {
    static get template() { return "web.HtmlEditor"; }

    constructor(props, env) {
      super(props, env);
      const p = this.props || {};
      this.editor = new HtmlEditor(this, {
        bodyAction: p.bodyAction || "html-editor-body",
        formatAction: p.formatAction || "html-editor-format"
      });
    }

    get name() { return (this.props && this.props.name) || ""; }
    get placeholder() { return (this.props && this.props.placeholder) || ""; }
    get readonly() { return Boolean(this.props && this.props.readonly); }
    get hint() { return (this.props && this.props.hint) || ""; }
    get editorClass() { return (this.props && this.props.editorClass) || ""; }
    get hideLink() { return Boolean(this.props && this.props.hideLink); }
    get bodyAction() { return (this.props && this.props.bodyAction) || "html-editor-body"; }
    get formatAction() { return (this.props && this.props.formatAction) || "html-editor-format"; }
    get showToolbar() {
      return !this.readonly && !(this.props && this.props.hideToolbar);
    }
    hasActions() {
      return (this.children || []).some((entry) => entry.slot === "editor-actions");
    }
    showFooter() {
      return this.showToolbar || Boolean(this.hint) || this.hasActions();
    }
    safeValue() {
      const value = this.props && this.props.value != null ? this.props.value : "";
      return runtime.markSafe ? runtime.markSafe(sanitizeHtml(value)) : sanitizeHtml(value);
    }
    value() { return this.editor.value(); }
    clear() { this.editor.clear(); }
    focus() {
      const field = this.editor.field();
      if (field && typeof field.focus === "function") field.focus();
    }
    onAction(action, event, target) {
      if (this.editor.handleAction(action, event, target)) return;
      if (this.props && typeof this.props.onAction === "function")
        this.props.onAction(action, event, target);
    }
    renderNow() {
      return this.editor.withDraft(() => super.renderNow());
    }
  }

  runtime.sanitizeHtml = sanitizeHtml;
  runtime.safeHref = safeHref;
  runtime.HtmlEditor = HtmlEditor;
  runtime.HtmlEditorComponent = HtmlEditorComponent;
export { sanitizeHtml, safeHref, HtmlEditor, HtmlEditorComponent };
