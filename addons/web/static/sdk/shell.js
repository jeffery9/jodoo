(function () {
  "use strict";
  const sdk = window.jodooSDK = window.jodooSDK || {};
  const BLOCKED = new Set(["__proto__", "prototype", "constructor"]);
  const SURFACES = ["navbar", "sidebar", "controlPanel", "searchPanel", "workspace",
    "commandPalette", "drawer", "statusBar"];

  function checkName(name, label) {
    if (typeof name !== "string" || !name || BLOCKED.has(name) || name.startsWith("__"))
      throw new Error("invalid " + label + ": " + name);
  }

  function escapeHtml(v) {
    return String(v == null ? "" : v)
      .replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;").replace(/'/g, "&#39;");
  }

  /** Minimal dependency-injection service bus with lazy singleton construction. */
  class ServiceContainer {
    constructor() { this.definitions = new Map(); this.instances = new Map(); }

    register(name, factory, options) {
      checkName(name, "service name");
      if (typeof factory !== "function") throw new Error("service factory must be a function");
      const opts = options || {};
      this.definitions.set(name, { factory: factory, singleton: opts.singleton !== false });
      this.instances.delete(name);
      return this;
    }

    has(name) { return this.definitions.has(name); }
    names() { return Array.from(this.definitions.keys()); }

    get(name) {
      checkName(name, "service name");
      const def = this.definitions.get(name);
      if (!def) throw new Error("unknown service: " + name);
      if (def.singleton && this.instances.has(name)) return this.instances.get(name);
      const instance = def.factory(this);
      if (def.singleton) this.instances.set(name, instance);
      return instance;
    }

    unregister(name) {
      this.definitions.delete(name);
      return this.instances.delete(name);
    }

    clear() { this.definitions.clear(); this.instances.clear(); }
  }

  /** Progressive shell surfaces where addons contribute ordered fragments. */
  class ShellRegistry {
    constructor() { this.sections = new Map(); }

    static get surfaces() { return SURFACES.slice(); }
    surfaces() { return SURFACES.slice(); }

    register(surface, key, handler) {
      if (!SURFACES.includes(surface)) throw new Error("unknown surface: " + surface);
      checkName(key, "surface key");
      if (typeof handler !== "function") throw new Error("surface handler must be a function");
      if (!this.sections.has(surface)) this.sections.set(surface, new Map());
      this.sections.get(surface).set(key, handler);
      return this;
    }

    render(surface, context) {
      const section = this.sections.get(surface);
      if (!section) return [];
      const out = [];
      for (const handler of section.values()) out.push(handler(context || {}));
      return out;
    }

    clear(surface) {
      if (surface === undefined) {
        const count = this.size();
        this.sections.clear();
        return count;
      }
      const section = this.sections.get(surface);
      if (!section) return 0;
      const count = section.size;
      section.clear();
      return count;
    }

    size() {
      let total = 0;
      for (const section of this.sections.values()) total += section.size;
      return total;
    }
  }

  /** Searchable command palette with no dynamic code evaluation. */
  class CommandPalette {
    constructor(options) {
      const opts = options || {};
      this.commands = new Map();
      this.root = opts.root || null;
      this.queryText = "";
      this.activeIndex = 0;
      this.opened = false;
      this.onSelect = opts.onSelect || null;
    }

    register(command) {
      if (!command || typeof command.id !== "string" || !command.id
          || typeof command.title !== "string" || !command.title
          || typeof command.run !== "function")
        throw new Error("invalid command");
      this.commands.set(command.id, command);
      return this;
    }

    unregister(id) { return this.commands.delete(id); }

    query(text) {
      const terms = String(text || "").toLowerCase().trim().split(/\s+/).filter(Boolean);
      const scored = [];
      for (const cmd of this.commands.values()) {
        const hay = [cmd.title, cmd.category || "", (cmd.keywords || []).join(" ")]
          .join(" ").toLowerCase();
        let score = 0;
        let matched = true;
        for (const term of terms) {
          if (!hay.includes(term)) { matched = false; break; }
          score += cmd.title.toLowerCase().includes(term) ? 3 : 1;
        }
        if (matched) scored.push({ command: cmd, score: score });
      }
      scored.sort((a, b) => b.score - a.score
        || a.command.title.localeCompare(b.command.title));
      return scored.map((s) => s.command);
    }

    open() {
      this.opened = true;
      this.queryText = "";
      this.activeIndex = 0;
      this.render();
      return this;
    }

    close() {
      this.opened = false;
      if (this.root) this.root.hidden = true;
      return this;
    }

    toggle() { return this.opened ? this.close() : this.open(); }
    isOpen() { return this.opened; }

    search(text) {
      this.queryText = String(text || "");
      this.activeIndex = 0;
      this.render();
      return this.query(this.queryText);
    }

    move(delta) {
      const matches = this.query(this.queryText);
      if (!matches.length) return;
      this.activeIndex = (this.activeIndex + delta + matches.length) % matches.length;
      this.render();
    }

    execute(id) {
      const cmd = typeof id === "string"
        ? this.commands.get(id) : this.query(this.queryText)[this.activeIndex];
      if (!cmd) return false;
      this.close();
      cmd.run();
      if (this.onSelect) this.onSelect(cmd);
      return true;
    }

    render() {
      const root = this.root || (typeof document !== "undefined"
        ? document.getElementById("command-palette") : null);
      if (!root || !this.opened) return;
      this.root = root;
      const matches = this.query(this.queryText);
      const options = matches.map((cmd, i) =>
        '<button type="button" role="option" aria-selected="' + (i === this.activeIndex) + '"'
        + ' class="palette-item' + (i === this.activeIndex ? " active" : "") + '"'
        + ' data-command="' + escapeHtml(cmd.id) + '">'
        + '<span>' + escapeHtml(cmd.title) + "</span>"
        + '<small>' + escapeHtml(cmd.category || "") + "</small></button>").join("");
      root.innerHTML = '<div class="palette-dialog">'
        + '<input class="palette-input" type="search" role="combobox"'
        + ' aria-expanded="true" aria-controls="command-palette-list"'
        + ' placeholder="Search commands..." value="' + escapeHtml(this.queryText) + '">'
        + '<div id="command-palette-list" class="palette-list" role="listbox">'
        + (options || '<div class="empty-state">No matching commands</div>')
        + "</div></div>";
      root.hidden = false;
      const input = root.querySelector(".palette-input");
      if (input && typeof input.focus === "function") input.focus();
    }
  }

  /** Accessible side drawer for contextual details without losing shell state. */
  class Drawer {
    constructor(options) {
      const opts = options || {};
      this.root = opts.root || null;
      this.opened = false;
      this.restoreFocus = null;
    }

    open(title, content) {
      const root = this.root || (typeof document !== "undefined"
        ? document.getElementById("drawer") : null);
      if (!root) return this;
      this.root = root;
      this.restoreFocus = typeof document !== "undefined" ? document.activeElement : null;
      root.innerHTML = '<div class="drawer-panel" role="document">'
        + '<div class="drawer-header"><h3>' + escapeHtml(title) + "</h3>"
        + '<button type="button" class="drawer-close" aria-label="Close drawer">&times;</button></div>'
        + '<div class="drawer-body">' + (content || "") + "</div></div>";
      root.hidden = false;
      this.opened = true;
      return this;
    }

    close() {
      this.opened = false;
      if (this.root) this.root.hidden = true;
      if (this.restoreFocus && typeof this.restoreFocus.focus === "function")
        this.restoreFocus.focus();
      return this;
    }

    isOpen() { return this.opened; }
  }

  /** Light/dark theme controller persisted in local storage without inline scripts. */
  class Theme {
    constructor(options) {
      const opts = options || {};
      this.storage = opts.storage !== undefined ? opts.storage
        : (typeof localStorage !== "undefined" ? localStorage : null);
      this.doc = opts.document !== undefined ? opts.document
        : (typeof document !== "undefined" ? document : null);
      this.stored = this.storage ? this.storage.getItem("jodoo_theme") : null;
      this.value = this.stored === "dark" ? "dark" : "light";
    }

    init() { return this.set(this.value); }
    current() { return this.value; }

    set(theme) {
      this.value = theme === "dark" ? "dark" : "light";
      if (this.storage) this.storage.setItem("jodoo_theme", this.value);
      if (this.doc && this.doc.documentElement)
        this.doc.documentElement.setAttribute("data-theme", this.value);
      return this.value;
    }

    toggle() { return this.set(this.value === "dark" ? "light" : "dark"); }
  }

  const Skeleton = {
    html(rows) {
      const count = Math.max(1, Number(rows) || 3);
      return '<div class="skeleton" aria-busy="true" aria-label="Loading">'
        + '<div class="skeleton-line"></div>'.repeat(count)
        + "</div>";
    }
  };

  const EmptyState = {
    html(title, message) {
      return '<div class="empty-state" role="status">'
        + '<strong>' + escapeHtml(title || "Nothing to display") + "</strong>"
        + (message ? "<p>" + escapeHtml(message) + "</p>" : "")
        + "</div>";
    }
  };

  sdk.Shell = {
    ServiceContainer: ServiceContainer,
    ShellRegistry: ShellRegistry,
    CommandPalette: CommandPalette,
    Drawer: Drawer,
    Theme: Theme,
    Skeleton: Skeleton,
    EmptyState: EmptyState,
    SURFACES: SURFACES,
    escapeHtml: escapeHtml
  };
  sdk.services = new ServiceContainer();
  sdk.shell = new ShellRegistry();
})();
