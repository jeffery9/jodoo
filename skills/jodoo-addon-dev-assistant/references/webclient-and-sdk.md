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

`index.html` loads all 15 modules with `defer` in dependency order, then the 15 runtime modules,
then `/web/app.js`:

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

`WebApp.sdkAsset` serves `/web/sdk/<name>.js` from a strict fifteen-file whitelist and
`WebApp.runtimeAsset` serves `/web/runtime/<name>.js` from a strict nineteen-file whitelist.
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
| `widgets.js` | Field widgets: `html` / `read` / `format` / `register` / `get` |
| `view.js` | `View` / `WithSearch` / `Controller` / `ViewBuilder`: OWCS view identity stack, IR fields, modifiers, object buttons |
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
- `odoo.patch(target, patchObj)` applies an ordered patch to a field widget, view renderer, or
  prototype. Overridden functions delegate to the previous layer through `this._super(...args)`;
  patches return `unpatchAll()`, and `odoo.unpatch(target, key)` restores the most recent layer
  from a per-target LIFO descriptor stack. `__proto__`, `prototype`, `constructor`, `__*`, and
  non-extensible targets are rejected.
- `app.js` defines core modules: `web.app`, `web.bus`, `web.rpc`, `web.session`,
  `web.onchange`, `web.actions`, `web.registry`, `web.fields`, `web.renderers`, `web.runtime`,
  `web.shell`, `web.wasm`, `web.core`. `web.fields` and `web.renderers` point to
  `runtime.widgets` and `runtime.viewRegistry`; field widgets and view components are
  extensible through ordered registries without replacing the registry entry.

```js
odoo.define("my_addon.field_patch", ["web.fields"], function (fields) {
  odoo.patch(fields.get("char"), {
    html(name, meta, value, ro) {
      return this._super(name, meta, value, ro) + ' data-my-addon="1"';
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
