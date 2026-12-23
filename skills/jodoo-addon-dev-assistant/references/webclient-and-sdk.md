# Web Addon, Backend Web and Browser SDK

## Physical Split

- `addons/web/` is an Odoo-style addon discovered by `AddonPackage.discover()`:
  `manifest.toml`, `data/web_views.xml`, `static/index.html`, `static/app.css`, `static/app.js`,
  `static/sdk/*.js`, and `static/wasm/domain.wasm`. It is installed and uninstalled through
  `ModuleManager`.
- `src/jodoo/core/web/` is the backend web layer containing `WebBackend`, `WebApp`,
  `WebClientProtocol`, `SsrRenderer`, and the `web/wasm/` assembler/generator. It holds no
  static resources; `WebBackend` and `WebApp` read shell assets through `AddonPackage`.

`WebApp` is the unified `/web/*` entry point and owns four responsibilities: the `web` install
gate (404 when uninstalled), shell and binary assets, launcher endpoints (`/web/apps`,
`/web/bootstrap`, `/web/view`), and delegation of `/web/session`, `/web/action/load`, and
`/web/dataset/*` to `WebClientProtocol`. `RpcServer` and `JodooServer` bridge `/web` and `/`
responses with `Reply.bytes()` and `contentType` so PNG icons pass through without UTF-8 decoding.

## Semantic SDK (`addons/web/static/sdk/`)

`index.html` loads all 14 modules with `defer` in dependency order, then `/web/app.js`:

| Module | Export |
| :--- | :--- |
| `bus.js` | `EventBus` |
| `expr.js` | `Expression` tokenizer/AST/evaluator, `pyTruthy`, `pyEquals` |
| `domain.js` | `Domain.parse`, `toRPC`, `parseString`, `evaluate` (WASM-aware) |
| `wasm.js` | `WasmDomain`: WebAssembly kernel loader with pure-JS fallback |
| `modifiers.js` | `Modifier.compile` / `evaluate` (`invisible`, `readonly`, `required`, `attrs`, `states`) |
| `arch.js` | `ArchCompiler.compile(xml, ir)` / `fromIr` (server IR hydration, XML fallback), `buttons`, `fields`, `searchSpec`, `layout`, `walk` |
| `rpc.js` | `RPCClient`, `RPCClient.list`, `JodooError`, `AccessError`, `ValidationError` |
| `session.js` | `SessionManager` (uid, context, generation) |
| `orm.js` | `RecordProxy` (dirty tracking, onchange hooks, `save`), `DisplayNames` (batch `name_get` cache) |
| `action.js` | `ActionManager` (action stack, handler admission, dispatcher) |
| `registry.js` | `Registry.category(...)` with safe keys (`field`, `renderer`, `action`) |
| `search.js` | `SearchManager` (search view filters, separator groups, text domain, groupby, URL hash state) |
| `shell.js` | `ServiceContainer`, `ShellRegistry`, `CommandPalette`, `Drawer`, `Theme`, `Skeleton`, `EmptyState` |
| `loader.js` | `ModuleLoader` + Odoo-style `define` / `require` / `patch` / `unpatch` |

`WebApp.sdkAsset` serves `/web/sdk/<name>.js` from a strict fourteen-file whitelist. CSP is
`default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:; connect-src 'self'`:
no external URLs, no `eval(`, and no `new Function`. `window.jodooSDK` is the SDK channel;
`window.jodoo` and `window.jodooComponents` remain the addon component contracts.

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
  `web.actions`, `web.registry`, `web.fields`, `web.renderers`, `web.shell`, `web.wasm`,
  `web.core`. Field widgets and
  the seven view renderers (`list`, `form`, `kanban`, `graph`, `pivot`, `calendar`, `dashboard`)
  are objects with methods, allowing patching without replacing the registry entry.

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

An addon declares `assets.css` and `assets.js` in `manifest.toml`; `loadAssets` appends them
in module install order after `/web/bootstrap`. Components register with
`window.jodooComponents.register(tag, { mount })` and are dispatched by `ir.actions.client`
with `action.tag`. Use `window.jodoo.dataset` / `window.jodoo.controller` for ACL-enforced
backend calls, and always escape dynamic values with `window.jodoo.escapeHtml`.
