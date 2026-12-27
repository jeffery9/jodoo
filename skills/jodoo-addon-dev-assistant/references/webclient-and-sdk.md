# Web Addon, Backend Web, SDK and Runtime

## Physical Split

- `addons/web/` is an Odoo-style addon discovered by `AddonPackage.discover()`:
  `manifest.toml`, `data/web_views.xml`, `static/index.html`, `static/app.css`, `static/app.js`,
  `static/sdk/*.js`, `static/runtime/*.js`, and `static/wasm/domain.wasm`. It is installed and
  uninstalled through `ModuleManager`.
- `src/jodoo/core/web/` is the backend web layer containing `WebBackend`, `WebApp`,
  `WebClientProtocol`, `SsrRenderer`, and the `web/wasm/` assembler/generator. It holds no
  static resources; `WebBackend` and `WebApp` read shell assets through `AddonPackage`.

`WebApp` is the unified `/web/*` entry point and owns four responsibilities: the `web` install
gate (404 when uninstalled), shell and binary assets, launcher endpoints (`/web/apps`,
`/web/bootstrap`, `/web/view`), and delegation of `/web/session`, `/web/action/load`, and
`/web/dataset/*` to `WebClientProtocol`. `RpcServer` and `JodooServer` bridge `/web` and `/`
responses with `Reply.bytes()` and `contentType` so PNG icons pass through without UTF-8 decoding.

## Semantic SDK (`addons/web/static/sdk/`)

`index.html` loads all 15 SDK modules with `defer` in dependency order, then the runtime
modules (`fields.js` before `widgets.js`), then `/web/app.js`:

| Module | Export |
| :--- | :--- |
| `bus.js` | `EventBus` |
| `expr.js` | `Expression` tokenizer/AST/evaluator, `pyTruthy`, `pyEquals` |
| `domain.js` | `Domain.parse`, `toRPC`, `parseString`, `evaluate` (WASM-aware) |
| `wasm.js` | `WasmDomain`: WebAssembly kernel loader with pure-JS fallback |
| `modifiers.js` | `Modifier.compile` / `evaluate` (`invisible`, `readonly`, `required`, `attrs`, `states`) |
| `arch.js` | `ArchCompiler.compile(xml, ir)` / `fromIr` (server IR hydration), `setParser` (runtime XML injection), `buttons`, `fields`, `searchSpec`, `layout`, `walk` |
| `rpc.js` | `RPCClient`, `RPCClient.list`, `JodooError`, `AccessError`, `ValidationError` |
| `session.js` | `SessionManager` (uid, context, generation, `setStorage`) |
| `orm.js` | `RecordProxy` (dirty tracking, `setSilent`, onchange hooks, `save`), `DisplayNames` (batch `name_get` cache) |
| `onchange.js` | `OnchangeManager`: `/web/dataset/onchange`, stale response discard, recursion bound, warning events |
| `action.js` | `ActionManager` (action stack, handler admission, dispatcher) |
| `registry.js` | Canonical `Registry.category(...)` with safe keys, sequence, `getEntries` and `UPDATE` events |
| `search.js` | `SearchManager` (search view filters, separator groups, text domain, groupby, URL hash state) |
| `shell.js` | DOM-free `ServiceContainer`, `ShellRegistry`, `Skeleton`, `EmptyState` |
| `loader.js` | `ModuleLoader` + Odoo-style `define` / `require` / `patch` / `unpatch` |

`WebApp.sdkAsset` serves `/web/sdk/<name>.js` and `WebApp.runtimeAsset` serves
`/web/runtime/<name>.js` from the resolved `web.assets_backend` manifest bundle only;
CSP is `default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:;
connect-src 'self'`: no external URLs, no `eval(`, and no `new Function`. `window.jodooSDK`
is the DOM-free semantic SDK channel, `window.jodooRuntime` owns components, all DOM
and views, and `window.jodoo` / `window.jodooComponents` remain the addon component
contracts. `runtime/index.js` injects `DOMParser` and `localStorage` into the SDK.

## Runtime (`addons/web/static/runtime/`)

| Module | Export |
| :--- | :--- |
| `component.js` | `Component`: props, state, `mount`/`mountInto`/`unmount`, child composition, `delegate`, region-wise `patchHtml`, bus cleanup |
| `registry.js` | `RuntimeRegistry`: compatibility adapters over canonical `sdk.registry` categories |
| `store.js` | `Store`, `ComposedStore`, `ViewStore`, `AsyncGate`: composable state and one scoped async generation authority |
| `fields.js` | Default field components by field type: `FieldComponent`, `fieldClasses` (`FieldChar`, `FieldText`, `FieldHtml`, `FieldBoolean`, `FieldSelection`, `FieldInteger`, `FieldFloat`, `FieldDate`, `FieldDateTime`, `FieldMany2one`, `FieldX2many`, `FieldOne2many`, `FieldMany2many`, `FieldMonetary`), `runtime.fields` API (`register` / `get` / `defaultComponent` / `componentProps` / `renderComponent` / `fallbackHtml` / `selectionOptions` / `parseIds`) |
| `widgets.js` | Widget overrides by widget name (`many2many_tags`, `boolean_toggle`, `priority`, `color`, `monetary`, `percentage`, `email`, `phone`, `url`, `image`) and the 22-key `formatters` registry: `registerWidget` (`register` alias) / `get` / `component` / `html` / `read` / `write` / `format`; `registerFieldComponent` delegates to `fields.js` |
| `view.js` | `View` / `WithSearch` / `Controller` / `ViewBuilder`: OWS view identity stack, IR fields, modifiers, object buttons |
| `shell.js` | `SHELL_SURFACES`, `CORE_SHELL_SURFACES`, `missingCoreShellSurfaces`, `ShellOutlet` / `installShellOutlets`, `resolveViewSurface` / `resolveClientActionSurface`, `buildFallbackUrl` / `handoffToFallback`, `NotificationCenter`, `extractSessionState`, `CommandPalette`, `Drawer`, `Theme`, `ShellUi`, `enrichSearchSpec` |
| `menu.js` | `MenuTree`: flat Odoo menu map -> apps, subsections, actionable items, action-id lookup |
| `chrome.js` | `AppsGrid`, `MenuNav`, `TabBar`, `ViewSwitcher`, `ShellChrome`: composable shell chrome child components |
| `search-view.js`, `list-view.js`, `form-view.js`, `kanban-view.js`, `chart-view.js` | Concrete view components (`search`, `list`, `form`, `kanban`, `graph`, `pivot`, `calendar`, `dashboard`) |
| `bridge.js` | `installAddonBridge`: `window.jodooBridge` with `_queue` flush, registration, bus and action APIs |
| `index.js` | `createViewBuilder` + `sdk.define("web.runtime", ...)` |

`app.js` is a thin shell assembly layer: it registers core services, mounts `ShellOutlet`
on the `[data-shell-surface]` regions, installs `window.jodooBridge`, builds `MenuTree`,
routes `menu_id` hash links, debounces `#search-input`, gates boot on
`missingCoreShellSurfaces()`, falls back on unimplemented view/action surfaces, manages
tabs, typed notifications and CSV downloads, and mounts views through `runtime.ViewBuilder`.
`WebApp` emits `X-WebClient-Shell: jodoo`, HTTP CSP with `frame-ancestors 'self'`,
`X-Content-Type-Options: nosniff`, and `Cache-Control` (`no-store` for shell/API,
`no-cache` for static assets). `test/js/dom-harness.js` executes the real `index.html`,
SDK, runtime and `app.js` inside a zero-dependency DOM/event/fetch sandbox.

## Component Composition and Template Files (mandatory)

Every UI component MUST compose lower-level components and MUST render from a
template file, never from JS-built structural HTML.

- **Composition**: high-level components (views, control panel, shell chrome, form
  sections, chatter) own layout/orchestration only and compose reusable lower-level
  components. Declare child hosts in the parent template as
  `<div data-slot="name"></div>` and register children with
  `this.add(child, "slot")`; `mountInto` / `mountChildren` mounts them into the
  slots, and `patchHtml` preserves live `[data-slot]` hosts on re-render. Children
  receive inputs via `props` / `env` (services, registries), MUST be independently
  mountable and MUST NOT query parent DOM or global `document`. Use props
  callbacks, env services or the event bus (`this.emit` / `this.on`) to
  communicate. A component reused in two places is defined once and composed (or
  shared as a `t-call` partial), never copy-pasted. Inheritance is reserved for
  registry class contracts (views, field components, widgets, board renderers).
- **Template files**: declare `static get template()` returning a
  `<t t-name="...">` name and keep markup under
  `addons/web/static/src/xml/*.xml` (`web.<Component>`) or
  `addons/<addon>/static/src/xml/*.xml` (`<addon>.<Component>`). Declare the XML in
  the manifest `[assets]` table (or legacy `data/assets.xml`); it is registered
  into `runtime.templates` by `t-name` before component scripts load. JS may only
  provide data, getters and helper fragments returned with `runtime.markSafe()`
  for `t-out`; never build component structure with string concatenation,
  template literals or `innerHTML`. Escape untrusted values with `t-esc`,
  `t-att-*` / `escapeHtml`; inline `style`, `eval(` and `new Function` are
  forbidden.
- **Template extension**: use named partials invoked with `t-call` and
  parameterised with `<t t-set="name" t-value="..."/>` children; use
  `data-region="name"` for in-place patched blocks. Addons extend by registering a
  same-named `<t t-name="...">` template (`runtime.registerTemplates` replaces the
  entry), overriding `static get template()` in a subclass to point at a new
  template, inserting a component into a `data-slot` host, or patching the class
  prototype. Keep template and slot names stable; never fork a whole template or
  component to change one region.
- **Renderer directives**: `t-name`, `t-esc`, `t-out`, `t-if`, `t-elif`, `t-else`,
  `t-foreach`, `t-as`, `t-key`, `t-set`, `t-value`, `t-call`, `t-att-*`
  (component slots are DOM `data-slot` hosts, not template `t-slot`).
- **Migration debt**: views, field components and widgets already follow this
  convention; `runtime/shell.js` (`ShellOutlet`), `runtime/chrome.js` (`AppsGrid`,
  `MenuNav`, `TabBar`, `ViewSwitcher`), `runtime/cog.js` and
  `addons/mail/static/src/js/mail_components.js` (`MailChatter`, `MailActivities`,
  `MailDiscuss`) still render JS-built HTML and must be moved to template files
  plus child-component composition when touched.

## Field Components and Widgets (development convention)

Default field rendering and widget overrides are separate mechanisms with separate
files, registries and precedence:

| Concept | Registry / API | File | Key | Rule |
| :--- | :--- | :--- | :--- | :--- |
| Field component | `runtime.fieldComponentRegistry` (`field_components`) / `runtime.fields.register(type, Class)` | `addons/web/static/runtime/fields.js` | field `type` (`char`, `text`, `html`, `boolean`, `selection`, `integer`, `float`, `date`, `datetime`, `many2one`, `one2many`, `many2many`, `monetary`, `geometry`) | Default behaviour and appearance of the field type |
| Widget | `runtime.widgetRegistry` (`fields`) / `runtime.widgets.registerWidget(name, Class)` | `addons/web/static/runtime/widgets.js` | arch `widget="..."` name | Forces a different behaviour and appearance over the type default |

Resolution in `runtime.widgets.get(meta)`: widget override (`meta.widget` / arch
`widget`) -> default field component for `meta.type` -> legacy plain-object widget
-> `char` fallback. `html` / `read` / `write` / `component` all use this resolution;
`runtime.fields.*` never reads widget overrides.

- **Ownership**: default field components, `FieldComponent` and `runtime.fields` live in
  `fields.js`; widget overrides, `registerWidget` and `formatters` live in `widgets.js`.
  Never register a widget override in `fields.js` or a type default in the `fields`
  widget category. Keep `fields.js` before `widgets.js` in `manifest.toml`,
  `static/index.html`, `test/js/helpers.js`, `test/js/dom-harness.js`, and
  `data/assets.xml` (`runtime.widgets` depends on `runtime.fields`).
- **Class contract**: a component extends `runtime.FieldComponent` or an existing
  default component; widget classes normally subclass the matching default component
  (`boolean_toggle` -> `FieldBoolean`, `priority`/`color` -> `FieldInteger`,
  `percentage` -> `FieldFloat`, `email`/`phone`/`url`/`image` -> `FieldChar`,
  `many2many_tags` -> `FieldMany2many`, `monetary` -> `FieldMonetary`).
- **Template**: declare `static get template()` returning `web.<Component>` and add
  the template to `addons/web/static/src/xml/web_views.xml`. Supported directives are
  `t-name`, `t-esc`, `t-out`, `t-if`, `t-elif`, `t-else`, `t-foreach`, `t-as`,
  `t-key`, `t-set`, `t-value`, `t-call` and `t-att-*`; inline `style` is forbidden
  by CSP.
- **Value contract**: `static read(el)` returns the typed record value (`el.checked`
  for boolean, `Number(el.value)` or `null` for numbers, `parseIds(el.value)` for
  x2many, `Number(el.value)` or `null` for many2one); optional
  `static write(el, value, meta)` updates the DOM control. Template scope exposes
  `name`, `meta`, `options`, `record`, `value`, `readonly`, `required`,
  `placeholder`, `label`, `action`, `widget` plus `labelText()`, `textValue()` and
  component helpers.
- **Hook contract**: `mountInto(container)` is called by the view; override
  `afterRender()` / `syncFromRecord()` for derived DOM state and `updateProps(next)`
  for reactive changes. Escape all attacker-controlled text (`escapeHtml` / `t-esc`),
  guard links with `safeHttpUrl` and images with `safeImageUrl`, and build selection
  options with `selectionOptions` (accepts flat lists and `[code, label]` pairs).
- **Extension**: `runtime.fields.register(type, Class)` (bridge
  `jodooBridge.registerFieldComponent`), `runtime.widgets.registerWidget(name, Class)`
  (bridge `jodooBridge.registerWidget`), or `odoo.patch(Class.prototype, {...})` using
  `this._super(...)` for ordered patches. Tests: `test/js/runtime.test.js` (registry
  and template mapping), `test/js/composition.test.js` (arch widget precedence and
  interactions), `test/js/app-contract.test.js` (component-free sandbox).

## Shell Semantics and Verification

- `window.jodoo.search` is a `SearchManager` bound to the compiled `<search>` IR. Filter
  domains are Odoo flat prefix arrays, OR-ed within a `<separator>` group and AND-ed across
  groups; default filters (`default="1"`), `uid` substitution, `<field filter_domain>` text
  templates, groupby, second groupby and numeric aggregates (`sum:<field>`, `avg:<field>`)
  are supported. The shell serializes this state into the URL hash and restores it on
  `hashchange`.
- `window.jodoo.names` is a `DisplayNames` cache over ACL-enforced `name_get` calls;
  `format(model, value, meta)` renders selection labels, boolean text, and relational names.
- Form views render `<group>` sections from `ArchCompiler.layout` with reactive
  `invisible`/`readonly`/`required` modifiers, required-field checks, Ctrl+S/Escape, and
  many2one selectors. `renderToken` discards stale async responses, and dataset GET
  responses report `generation` so registry replacements are detected.
- Form edits trigger `/web/dataset/onchange` through `sdk.OnchangeManager`; returned field
  diffs are applied silently via `RecordProxy.setSilent`, stale responses are discarded and
  warnings are surfaced as notifications.
- `runtime.ListView` exports a UTF-8 BOM CSV through the `download` event with the model
  filename; the notification center renders recent messages in the drawer.
- `runtime.MenuTree` parses flat Odoo menus into apps, subsections and actionable items, and
  `app.js` resolves `menu_id` hash deep links through it. `runtime/shell.js` tracks core shell
  surfaces with a progressive takeover gate; `runtime/bridge.js` installs `window.jodooBridge`
  with `_queue` flush and action/bus delegation.
- Dataset GET endpoints accept `views`, `fields`, `groupby` and `aggregates` as
  comma-separated strings or JSON arrays.
- `run-js-tests.sh` runs `test/js/*.test.js` with Node's built-in `node:test` (no third-party
  packages) as the second stage of `./run-tests.sh`.

## AOT IR, SSR/Hydration, Shell Services and WASM Kernel

- `ViewIrCompiler` compiles combined view arch to a semantic JSON IR (`tag`, `attrs`,
  `children`, text nodes) cached per distinct arch string; `ViewService.getView` attaches it
  as `ir` to `/web/view` and `/web/dataset/load_views` descriptors. `ArchCompiler.compile(xml,
  ir)` and `fromIr` hydrate compiled modifiers and directives from that IR, using `DOMParser`
  only when `ir` is absent.
- `SsrRenderer` renders the `/web` first screen (launcher, menus, optional ACL-filtered
  record table) and embeds an inert `application/json` payload in
  `<script type="application/json" id="jodoo-hydration">`. All dynamic values are HTML-escaped
  and JSON escapes `<`, `>`, `&`, U+2028 and U+2029. `app.js` reads the payload, hydrates
  state without redundant bootstrap calls, and reuses the SSR DOM. Access errors degrade to
  an accessible empty state with client-side recovery.
- `sdk.services` is a `ServiceContainer` (lazy singleton/transient factories with DI);
  `sdk.shell` is a `ShellRegistry` with progressive surfaces (`navbar`, `sidebar`,
  `controlPanel`, `searchPanel`, `workspace`, `commandPalette`, `drawer`, `statusBar`).
  `app.js` registers `web.shell` and core services, wires Ctrl+K command palette, theme
  toggle, drawer, skeletons and empty states, and `app.css` provides light/dark CSS variables,
  focus-visible, responsive off-canvas sidebar and reduced-motion support.
- `host/WasmBuild.java` emits `addons/web/static/wasm/domain.wasm` deterministically from
  `WasmKernelGenerator` at build time. `/web/wasm/domain.wasm` serves the 700-byte WebAssembly
  MVP binary as `application/wasm`; exports are `memory`, `eval_leaf`, `combine`, and
  `prefix_eval` (bounded 32-frame explicit stack over integer-encoded record fields).
  `sdk.wasmDomain.load` validates and instantiates it asynchronously; `Domain.evaluate`
  prefers the kernel for numeric/boolean prefix domains and falls back to JavaScript for
  unsupported operators, missing fields, or environments without WebAssembly.

## Odoo-style `define` and `patch`

`loader.js` installs `window.odoo` always, and `window.define` / `window.require` only when
absent; the same API is exposed on `window.jodooSDK` and `window.jodoo`.

- `odoo.define(name, deps?, factory)` registers a module; `factory(require)` is used when `deps`
  is empty and the factory declares one argument, otherwise `factory(...deps)` receives resolved
  dependencies. `require` resolves in topological order, rejects cycles (`circular dependency`),
  duplicates, unknown modules, and unsafe names.
- `odoo.patch(target, patchObj)` applies an ordered patch to a field/view component
  class prototype or another object. Overridden functions delegate to the previous layer
  through `this._super(...args)`;
  patches return `unpatchAll()`, and `odoo.unpatch(target, key)` restores the most recent layer
  from a per-target LIFO descriptor stack. `__proto__`, `prototype`, `constructor`, `__*`, and
  non-extensible targets are rejected.
- `app.js` defines core modules: `web.app`, `web.bus`, `web.rpc`, `web.session`,
  `web.onchange`, `web.actions`, `web.registry`, `web.fields`, `web.renderers`, `web.runtime`,
  `web.shell`, `web.wasm`, `web.core`. `web.fields` and `web.renderers` point to
  `runtime.widgets` and `runtime.viewRegistry`; default field components are exported by
  `runtime.fields` / `runtime.fieldClasses`. Field and view components are extensible
  through ordered registries and prototype patches without replacing the registry entry.

```js
odoo.define("my_addon.field_patch", ["web.runtime"], function (runtime) {
  odoo.patch(runtime.fieldClasses.FieldChar.prototype, {
    labelText() {
      const base = this._super();
      return base ? base + " (custom)" : base;
    }
  });
});
```

Because the strict CSP forbids dynamic evaluation, Odoo 18's compile-time `super.method()`
sugar is **not** used; patches use the explicit `this._super` protocol, matching the ordered
function-layer chain of the Java ORM.

## Addon Browser Components

An addon declares its paths in the `[assets]` table of `manifest.toml` under a bundle key
such as `"web.assets_backend"`; `loadAssets` appends them in module install order after
`/web/bootstrap`. Components register with
`window.jodooComponents.register(tag, { mount })` and are dispatched by `ir.actions.client`
with `action.tag`. Use `window.jodoo.dataset` / `window.jodoo.controller` for ACL-enforced
backend calls, and always escape dynamic values with `window.jodoo.escapeHtml`.

A complete addon UX surface declares both sides in the package:

- **Views, actions and menus**: list primary views in `views/<name>_views.xml` and list the
  file in `manifest.toml` `data`; declare window actions with valid `view_mode` values, a
  nested `ir.ui.menu` tree using `.action_*` / `.menu_*` refs, and an `ir.actions.client`
  record whose `tag` matches the component registry tag and whose `res_model` exists.
- **Kanban board renderer**: put `<kanban js_class="<board_key>" default_group_by="...">`
  in the kanban arch, subclass `runtime.KanbanView`, override `cardDecoration(record)` to
  append metadata badges from `this.fields` / `this.formatValue`, and register the subclass
  with `sdk.registry.category("views").add("<board_key>", {type: "kanban", Controller, props})`.
- **Client action component**: subclass `runtime.Component` with escaped fragment `html()`,
  `data-action` handlers in `onAction`, and `mount(container, payload, jodoo)` receiving
  `window.jodoo`; use `dataset.callKw(model, method, args, kwargs)` for model methods,
  `dataset.loadViews` / `dataset.searchRead` / `dataset.readGroup` for view data,
  `names.load` for display names, `jodoo.openForm` / `jodoo.ui.openView` for navigation, and
  `jodoo.notify` for feedback. Declare model-level methods with `MethodKind.MODEL` so
  `callKw` passes the argument list directly; record-level methods take `[[id], ...args]`.
- **Dedicated styles**: keep a `static/src/css/<name>.css` using `web` theme tokens
  (`--surface`, `--border`, `--odoo-purple`, `--warn/--ok/--error`); never add inline styles,
  `<script>`, external URLs, `innerHTML`, `eval(` or `new Function`.
- **Tests and gates**: add `[tests] js = ["tests/js/<name>.test.js"]` alongside Java BDD
  tests, cover manifest/data/assets plus rendering, escaping and backend dispatch, and run
  `verify_addon.sh` (it validates `[assets]` files and multi-line TOML arrays) plus
  `node --check` and `./run-tests.sh`.
