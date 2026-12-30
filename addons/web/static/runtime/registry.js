(function () {
  "use strict";
  const runtime = window.jodooRuntime = window.jodooRuntime || {};
  const sdk = window.jodooSDK;

  /** Compatibility adapter over the canonical OWS Registry (single source of truth). */
  class RuntimeRegistry {
    constructor(label, category) {
      this.label = label || "registry";
      this.category = category || ("runtime." + this.label);
      this.canonical = sdk.registry.category(this.category);
      this.version = this.canonical.getEntries().length;
      this.canonical.addEventListener("UPDATE", () => { this.version++; });
    }

    add(name, item, options) {
      const opts = options || {};
      if (opts.force === false && this.canonical.contains(name)) return this;
      const effective = this.canonical.contains(name) && opts.force === undefined
        ? Object.assign({}, opts, { force: true }) : opts;
      this.canonical.add(name, item, effective);
      return this;
    }

    has(name) { return this.canonical.contains(name); }
    get(name) {
      if (!this.canonical.contains(name))
        throw new Error(this.label + " entry not found: " + name);
      return this.canonical.get(name);
    }
    find(name) { return this.canonical.get(name, null); }
    sequenceOf(name) {
      const meta = this.canonical.meta.get(name);
      return meta ? meta.sequence : 50;
    }
    remove(name) { return this.canonical.remove(name); }
    keys() { return this.getEntries().map((e) => e[0]); }
    getEntries() { return this.canonical.getEntries(); }
    clear() {
      for (const key of this.keys()) this.canonical.remove(key);
      return this;
    }
  }

  runtime.RuntimeRegistry = RuntimeRegistry;
  runtime.componentRegistry = new RuntimeRegistry("component", "runtime.components");
  runtime.viewRegistry = new RuntimeRegistry("view", "runtime.views");
  runtime.fieldComponentRegistry = new RuntimeRegistry("fieldComponent", "fields");
  runtime.widgetRegistry = new RuntimeRegistry("widget", "fields");
  runtime.formCompilerRegistry = new RuntimeRegistry("formCompiler", "form_compilers");
  runtime.actionRegistry = new RuntimeRegistry("action", "actions");
  runtime.viewWidgetRegistry = new RuntimeRegistry("viewWidget", "view_widgets");
  runtime.errorHandlerRegistry = new RuntimeRegistry("errorHandler", "error_handlers");
  runtime.errorNotificationRegistry = new RuntimeRegistry("errorNotification", "error_notifications");
  runtime.errorDialogRegistry = new RuntimeRegistry("errorDialog", "error_dialogs");
  runtime.formatterRegistry = new RuntimeRegistry("formatter", "formatters");
})();
