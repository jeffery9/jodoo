# Web Addon and Backend Web

The web layer is split into two physically separate parts:

1. **Web addon** — `addons/web/`, an Odoo-style addon package with its own
   `manifest.toml`, launcher XML data and browser assets.
2. **Backend web** — `src/jodoo/core/web/`, the core HTTP/webclient layer that
   serves the shell, metadata endpoints and dataset protocol.

No HTML, CSS, JavaScript or XML is embedded in Java source literals, and the
core HTTP layer does not hardcode a browser entry point. Both parts share the
same classpath `AddonPackage` convention as external addons such as `project`; the
backend web layer reads the web addon's assets through `AddonPackage` rather
than owning its own resource directory.

## 1. Package Layout

```
addons/web/
├── manifest.toml          # Odoo-style __manifest__.py equivalent
├── data/
│   └── web_views.xml      # Initialization data: menu, act_window, view
└── static/
    ├── index.html         # CSP shell with progressive surfaces, initial state and island placeholders
    ├── app.css            # Self-contained responsive design system (light/dark)
    ├── app.js             # Thin shell assembly, services and hash routing
    ├── sdk/               # 15 framework-free semantic modules
    ├── runtime/           # Component, registry, field-component, widget, view and addon-bridge modules
    └── wasm/
        └── domain.wasm    # Build-time WebAssembly MVP domain kernel

src/jodoo/core/web/
├── WebBackend.java        # Backend bridge: addon identifiers and asset access
├── WebApp.java            # Browser routes, shell and launcher endpoints
├── WebClientProtocol.java # Session, action and dataset endpoints
├── MethodDispatcher.java # Shared model method dispatch for /jsonrpc and /web/dataset/call_kw
├── SsrRenderer.java       # ACL-filtered first-screen HTML + JSON initial state and islands
└── wasm/
    ├── WasmAssembler.java         # Pure JDK WebAssembly MVP binary assembler
    └── WasmKernelGenerator.java   # Deterministic domain kernel generator
```

`addons/web/manifest.toml` declares `name = "web"`, `application = true`,
`auto_install = true`, `data = ["data/web_views.xml", "data/assets.xml"]`, and an
`[assets]` table for the browser bundles.
`data/web_views.xml` uses Odoo-style `<record model="..." id="..."><field name="...">`
rows; the `<arch>` field carries view XML inside the data file, not inside Java
source. `AddonPackage.parseXmlData` enables secure processing, disables DOCTYPE
and external entities, and reads only direct `<field>` children of each
`<record>` so nested `<field>` elements inside `<arch>` are not mistaken for
record fields.

## 2. Lifecycle and Resource Loading

`web` is discovered by `AddonPackage.discover()` alongside every other addon
under `addons/`. `WebBackend.installAuto(modules)` is a convenience helper that
registers only the `web` manifest when absent and calls `modules.installAuto()`;
host startup uses `AddonPackage.registerAll(modules)` followed by
`modules.restore(store)` so all addons are discovered while persisted enablement
is preserved. Installation
writes the XML data through `Env`, registers xmlids (`web.menu_web`,
`web.action_apps`, `web.view_module_list`), and publishes one atomic
`Registry` generation. Uninstall removes the launcher data and xmlids;
`WebApp.handle` then returns `404 {"error": "web module is not installed"}`
for every web route, because the routes belong to the installed `web` addon.

`WebBackend.html()`, `css()` and `js()` delegate to
`AddonPackage.text("web", ...)` which resolves `/addons/web/...` on the
classpath. `run-tests.sh`, `run-server.sh`, and `docker/Dockerfile` copy every
non-`.java` file under `src/` and every file under `addons/` into the classpath
output directory at its relative path, so the same package layout works from
tests, local startup, and the container image.

## 3. Routes and Protocol

| Route | Method | Handler | Purpose |
| :--- | :--- | :--- | :--- |
| `/web`, `/web/` | GET/HEAD | `WebApp` + `SsrRenderer` | Server-rendered first screen (`text/html; charset=utf-8`) from `addons/web/static/index.html` with ACL-filtered launcher/menus/records and an inert `application/json` hydration payload |
| `/web/app.css`, `/web/app.js` | GET/HEAD | `WebApp` | Addon static assets |
| `/web/sdk/<name>.js` | GET/HEAD | `WebApp` | Semantic SDK modules whitelisted by the resolved `web.assets_backend` manifest bundle |
| `/web/runtime/<name>.js` | GET/HEAD | `WebApp` | Runtime component/view modules whitelisted by the resolved bundle |
| `/web/wasm/domain.wasm` | GET/HEAD | `WebApp` | Build-time WebAssembly MVP domain kernel (`application/wasm`) |
| `/web/apps`, `/web/bootstrap` | GET/HEAD | `WebApp` | Top-level menu applications, menu tree, addon asset descriptors, `esm` attachment URLs, `qweb` route and checksum-carrying `compiled` URLs |
| `/web/assets/<bundle>/<version>/<i>.<kind>`, `/compiled.<kind>` | GET/HEAD | `WebApp` + `AssetPipeline` + `AssetAttachmentService` | Versioned single assets and compiled js/css products stored in `ir.attachment`; `?debug=assets` skips minification |
| `/web/webclient/qweb/<version>` | GET/HEAD | `WebApp` + `AssetBundleCompiler` | Concatenated, unminified QWeb/OWL templates for the client template library |
| `/web/content/<id>` | GET/HEAD, POST | `WebApp` + `AttachmentServing` | `ir.attachment` upload and public/ACL/token-gated serving; generated ES-module bundles use immutable cache headers |
| `/web/view` | GET/HEAD | `WebApp` | View descriptor with server-compiled semantic `ir` and visible fields for a model |
| `/web/session` | GET/HEAD, POST | `WebClientProtocol` | Identity, generation, version, user/company, `set_uid` |
| `/web/action/load` | GET/HEAD | `WebClientProtocol` | Action descriptor and views, server actions marked executable |
| `/web/action/run` | POST | `WebClientProtocol` | Executes `ir.actions.server` through compiled Java handlers and returns `{"result": ..., "generation": ...}` |
| `/web/dataset/search_read` | GET/HEAD | `WebClientProtocol` | Domain, fields, sort, limit, offset, `generation` |
| `/web/dataset/load_views` | GET/HEAD | `WebClientProtocol` | View descriptors with server-compiled semantic `ir`, fields, filters, groupby, `generation` |
| `/web/dataset/read_group` | GET/HEAD | `WebClientProtocol` | Grouped aggregate rows and `generation` |
| `/web/dataset/onchange` | POST | `WebClientProtocol` + `OnchangeService` | Model `onchange` method chains and computed-field diffs with ACL filtering and `generation` |
| `/web/dataset/call_kw` | POST | `WebClientProtocol` | `create`/`write`/`unlink`/`read`/`search`/`search_count`/`search_read`/`read_group`/`name_get`/`fields_get`/`load_menus`/`get_action`/`get_view`/`get_views` and `env.invoke` |
| `/web/addons/<addon>/<path>` | GET/HEAD | `WebApp` + `AddonPackage` | Installed addon `static/` and `icons/icon.png` assets |

`WebApp.handle` is the single entry point for every `/web/*` route: it performs
the `web` installation gate, serves shell and asset responses itself, and
delegates the protocol routes to `WebClientProtocol`.

Unknown routes return 404; unsupported methods return 405; malformed parameters
or denied access return 400 or 403. All dynamic JSON data is derived from the
current `Registry` generation through `Env` with the caller's uid. The dataset
GET endpoints accept `views`, `fields`, `groupby` and `aggregates` either as
comma-separated strings or as JSON arrays so the browser SDK can send arrays
without manual encoding, and report `generation` so the shell detects registry
replacements.

## 4. Browser Client

`addons/web/static/index.html` declares CSP `default-src 'self'; style-src 'self';
script-src 'self'; img-src 'self' data:; connect-src 'self'`, an opaque white
background, and the `tabs`, `notifications`, `view-switcher`, `search-bar`,
`nav`, and `content` regions. `static/app.js` is a thin shell assembly layer:
it launches the application, registers DI services and shell surfaces, installs
`window.jodooBridge`, constructs `MenuTree`, routes hash links (including
`menu_id`), manages tabs, notifications, debounced search and CSV downloads, and
mounts views through `runtime.ViewBuilder`. All view rendering lives in
`static/runtime/`. `SearchManager` evaluates search
view filters (Odoo flat prefix domains, `<separator>` groups OR-ed within a
group and AND-ed across groups, `default="1"`, `<field filter_domain>` text
templates, `uid` substitution and filter contexts), groupby and numeric
aggregates; the shell serializes that state into the URL hash for deep links
and browser history, guards asynchronous renderers with `renderToken`, and
refreshes its status when a response reports a newer `generation`.
`ArchCompiler.layout` renders form `<group>` sections from arch IR with
reactive `invisible`/`readonly`/`required` modifiers on field changes and
buttons, required-field validation, Ctrl+S/Escape shortcuts, and many2one
selectors populated from ACL-enforced `name_get` searches. `DisplayNames`
batches `name_get` calls and caches relational labels for list, kanban, graph
and pivot views; list grouping uses `read_group` with expandable group rows,
and calendar renders the displayed month rather than a fixed date. Form edits
call `/web/dataset/onchange` through `sdk.OnchangeManager`, apply field diffs
silently via `RecordProxy.setSilent`, discard stale responses and surface
warnings. `runtime.ListView` exports a UTF-8 BOM CSV through the `download`
event using the model filename; the notification center renders recent messages
in the drawer. All dynamic values pass through `escapeHtml` before DOM
insertion; the graph view uses an inline SVG with an opaque white `<rect>`
background.

`static/app.css` uses only local CSS custom properties and system fonts; no
external URL or third-party library appears in any asset.

## 5. Access-Control and Security Boundaries

The web routes use the same three-layer `AccessControl` as JSON-RPC: model
rights, `FieldDef.groups` field visibility, and `ir.rule` record domains.
`/web/view` checks the caller's model read right, reads system view descriptors
through a root `Env`, and filters the returned field map to the caller's visible
fields. Dataset endpoints evaluate with the caller's `Env`.

The webclient has no HTTP authentication, TLS, or server-side session cookie:
the uid is taken from the query/body or the `/web/session` `set_uid` action, so
the host must authenticate requests before exposing `/web`. `ir.actions.server`
rows are executable through `ServerActionService`: `/web/action/run` runs an
authored code block (`ServerActionCode`), compiled Java handler, model method,
formula or child chain on the caller's `Env`,
and `ActionManager.doAction` dispatches any returned `ir.actions.*` descriptor.
There is no Python execution, scripting engine, or runtime code generation, and
no filestore serving or binary attachment download route in the web addon.

Defense-in-depth guards are enforced consistently on every route and error:
`WebApp.handle` applies CSP, `nosniff` and `no-store` to 4xx responses as well
as successes; SDK, runtime and addon asset paths are resolved only through
strict whitelists and `AddonPackage` path guards; `SsrRenderer` HTML-escapes
dynamic names/values and emits an inert JSON hydration block with `<`, `>`,
`&` and Unicode line separators escaped; `/web/profile` requires an explicit
positive uid matching the session uid and only allows the profile field
allowlist; `runtime.fallbackNoticeHtml` renders only same-origin relative
handoff links. Security regression scenarios live in
`features/webclient.feature` and `test/js/app-contract.test.js` /
`test/js/app-runtime.test.js`.

## 6. Why `WebApp` Remains in Backend Web

`WebApp.java` (`src/jodoo/core/web/WebApp.java`) is the unified `/web/*` entry
point, not a redundant wrapper. It owns four responsibilities that no other
component currently performs:

| Responsibility | Implementation | Why another component cannot absorb it |
| :--- | :--- | :--- |
| `web` installation gate | `handle()` checks `WebBackend.NAME` state and returns `404 {"error": "web module is not installed"}` for every web route | `RpcServer` is a pure dispatcher and must not know addon lifecycle |
| Shell and binary assets | `/web`, `/web/app.css`, `/web/app.js`, `/web/addons/<addon>/<path>`; `Response.raw` carries `byte[]` so PNG icons bypass UTF-8 decoding | `WebClientProtocol` is JSON-only; `AddonRouter.Result` carries only a `String` body and cannot return icons |
| Launcher and metadata endpoints | `/web/apps`, `/web/bootstrap`, `/web/view`, including ACL field filtering and root-menu app discovery | Depends on `MenuService`, `ViewService`, `ModelIntrospector` and `XmlIds`, unrelated to the dataset protocol |
| Protocol delegation | Forwards `/web/session`, `/web/action/load` and `/web/dataset/*` to `WebClientProtocol` | Keeps the protocol handler free of HTTP resources and installation gates |

Its coupling to the `web` addon is limited to three points: the `WebBackend.NAME`
gate, the `WebBackend.html()`/`css()`/`js()` shell reads, and the
`WebBackend.XMLID_MENU` special case in `launcherMenuId`. The rest of the class
is generic backend web logic, so it belongs in `src/jodoo/core/web/` rather than
in `addons/web/`.

Two optional evolutions are **not implemented**: moving `/web`, `/web/apps`,
`/web/bootstrap` and `/web/view` into compiled `AddonController` handlers in
`addons/web` (which first requires `AddonRouter` to support binary responses and
`/web` prefix routes, leaving `WebApp` as a thin delegate); or merging the small
`WebBackend` bridge into `WebApp` to reduce `src/jodoo/core/web/` to two classes.

## 7. Semantic SDK, Runtime and Layered Browser App

The browser client follows the three-layer split of the reference
`odoo-client-sdk` (`packages/sdk` + `runtime` + `apps/web-client`), reimplemented
in plain browser JavaScript with zero third-party libraries and no dynamic
evaluation (`eval` / `new Function` are absent, so the strict CSP
`script-src 'self'` holds).

```
addons/web/static/
├── index.html                 # Loads SDK, then runtime, then app.js in dependency order
├── app.css                    # Self-contained stylesheet
├── app.js                     # Composition root only: instantiate, wire, route and hydrate
├── sdk/                       # DOM-free semantic layers (window.jodooSDK)
│   ├── bus.js                 # EventBus: closed notification channel
│   ├── expr.js                # Expression: Python-like tokenizer, AST, evaluator
│   ├── domain.js              # Domain: parse / toRPC / parseString / evaluate (WASM-aware)
│   ├── wasm.js                # WasmDomain: WebAssembly kernel loader with JS fallback
│   ├── modifiers.js           # Modifier: compile + evaluate attrs/states/invisible/readonly/required
│   ├── arch.js                # ArchCompiler: server IR hydration / injected XML parser, searchSpec + layout
│   ├── rpc.js                 # RPCClient + runAction + list query helper + typed errors
│   ├── session.js             # SessionManager: uid, context, generation, injected storage
│   ├── orm.js                 # RecordProxy + DisplayNames (batch name_get cache, setSilent)
│   ├── onchange.js            # OnchangeManager: dataset onchange, stale guard, recursion bound
│   ├── action.js              # ActionManager: action stack, server action execution, dispatcher
│   ├── registry.js            # Registry: canonical ordered categories with UPDATE events
│   ├── search.js              # SearchManager: search view domains, groupby, hash state
│   ├── shell.js               # ServiceContainer, ShellRegistry, Skeleton, EmptyState (DOM-free)
│   └── loader.js              # ModuleLoader + Odoo-style define / require / patch / unpatch
├── runtime/                   # All DOM, components, views and addon bridge (window.jodooRuntime)
│   ├── component.js           # Component: props, state, mount/unmount, delegated data-action, bus cleanup
│   ├── registry.js            # RuntimeRegistry: compatibility adapters over canonical sdk.registry
│   ├── fields.js              # Default field components by field type: FieldComponent, fieldClasses, fields API
│   ├── widgets.js             # Widget overrides by widget name plus formatters: registerWidget / html / read / write / format
│   ├── view.js                # View / WithSearch / Controller / ViewBuilder, view descriptions
│   ├── shell.js               # SHELL_SURFACES, takeover gate, ShellOutlet, CommandPalette, Drawer, Theme, ShellUi
│   ├── menu.js                # MenuTree: flat menu map -> apps, subsections and actionable items
│   ├── chrome.js              # AppsGrid, MenuNav, TabBar, ViewSwitcher, ShellChrome
│   ├── navbar.js              # NavBar, MenuDropdown, UserMenu: systray + user_menuitems identity
│   ├── cog.js                 # Cog: Print / Actions groups, multi-record and bound actions
│   ├── control-panel.js       # ControlPanel: breadcrumb, create/edit/save/discard, pager, cog, search
│   ├── action-container.js    # ActionContainer: active action and view lifecycle
│   ├── search-view.js         # SearchView: filters, groupby, favorites, aggregate, page size
│   ├── list-view.js           # ListView: sort, paging, grouping, aggregates, CSV export, object buttons
│   ├── form-view.js           # FormView: grouped layout, reactive modifiers, onchange, validation
│   ├── kanban-view.js         # KanbanView: grouped cards and object buttons
│   ├── chart-view.js          # GraphView, PivotView, CalendarView, DashboardView
│   ├── bridge.js              # installAddonBridge: window.jodooBridge with _queue flush
│   └── index.js               # DOM capability injection, createViewBuilder, sdk.define("web.runtime", ...)
└── wasm/
    └── domain.wasm            # Build-time WebAssembly MVP domain kernel
```

`WebApp.sdkAsset` serves `/web/sdk/<name>.js` and `WebApp.runtimeAsset`
serves `/web/runtime/<name>.js` from the resolved `web.assets_backend` manifest
bundle only, both returning `application/javascript; charset=utf-8` or 404 for
unknown modules. `index.html` loads the SDK scripts with `defer`
first, then runtime modules, then `/web/app.js`; `window.jodooSDK` and
`window.jodooRuntime` are the only channels between layers. The SDK has no DOM,
rendering or composition: `runtime/index.js` injects `DOMParser` into
`ArchCompiler.setParser` and `localStorage` into `SessionManager.setStorage`,
and `app.js` injects storage explicitly when constructing the session.
Dependency direction is one way: the semantic core (`bus`, `expr`, `domain`,
`modifiers`, `arch`, `search`) has no RPC dependency; transport and state
(`rpc`, `session`, `orm`, `onchange`, `action`, `registry`) consume the core;
`loader.js` provides the Odoo-style module/patch layer; `runtime` owns all DOM
components, progressive shell surfaces, views and registry adapters on top of
the canonical `sdk.registry`; `app.js` is only the composition root, while
exposing `window.jodoo` and `window.jodooComponents` unchanged for addon client
actions, while addon views extend the stack through `js_class` descriptions such
as `project_board`.

`ViewIrCompiler` compiles each combined view `<arch>` into a semantic JSON IR on
the server once per distinct arch string (bounded cache) and `ViewService.getView`
attaches it as `ir` to every view descriptor returned by `/web/view` and
`/web/dataset/load_views`. `ArchCompiler.compile(xml, ir)` prefers that AOT IR
via `fromIr` / `hydrate` (compiling modifiers and directive metadata without
`DOMParser`), falling back to client XML compilation only when `ir` is absent.
`ArchCompiler.buttons`,
`ArchCompiler.fields`, `ArchCompiler.searchSpec` and `ArchCompiler.layout` read
object buttons, field order, search view filters/groupbys and grouped form
layout from the IR, and `Modifier.evaluate` applies record-aware `invisible` /
`readonly` / `required` modifiers before rendering and on every field change.
`runtime.ViewBuilder` mounts `search`, `list`, `form`, `kanban`, `graph`,
`pivot`, `calendar` and `dashboard` components with a `renderToken` guard;
`runtime.fields` supplies the default field component per field type
(`field_components` category, `runtime.fieldComponentRegistry`), `runtime.widgets`
supplies forced widget overrides keyed by arch `widget` names (`fields` category,
`runtime.widgetRegistry`) and the formatter registry; `ViewComponent` centralizes
domain, aggregates, object buttons and CSV export. Form edits go through
`RecordProxy` with dirty tracking, `save()` delegation to `RPCClient.callKw`, and
`OnchangeManager` calling `/web/dataset/onchange` for model method chains and
computed-field diffs, while `DisplayNames` resolves relational labels through
`name_get`.

`KanbanView` groups by the arch's `default_group_by`, then the search groupby, then
the first selection/many2one/boolean field. When the grouping field is a selection,
its columns, order and labels come from the server's `fields_get` selection
metadata, so every declared value renders even when empty; other grouping fields
fall back to record buckets. `cardHtml` is the card presentation and
`cardDecoration` is the extension hook: an addon registers a `js_class` view
description in `sdk.registry.category("views")` whose Controller extends
`KanbanView` and overrides only the decoration, never the page.
`ActionContainer.openView` opens the first requested `view_mode` that is actually
loaded (an explicit hash view or a requested record still wins), and `app.js`
`applyHash` passes the deep-linked action's own `view_mode` rather than a
hardcoded view order.

`run-js-tests.sh` executes `test/js/*.test.js` with Node's built-in `node:test`
and `node:assert` (no third-party packages) as the second stage of the unified
`./run-tests.sh` gate. `test/js/dom-harness.js` parses the real `index.html`,
loads the real SDK, runtime and `app.js` scripts in order inside a zero-dependency
DOM/event/fetch sandbox, and executes the browser application end to end
(boot, navigation, form save, onchange, hydration, CSV export and notifications).
The suite covers expression/domain/modifier evaluation, server IR hydration and
arch layout, RPC client, session, record proxy, display names, onchange,
action manager, module loader and patching, search view semantics, shell
services, runtime components/registries/widgets/MenuTree/bridge, WebAssembly
kernel, and browser asset contracts.

**Boundaries**: the template renderer supports `t-name`, `t-esc`, `t-out`,
`t-if`, `t-elif`, `t-else`, `t-foreach`, `t-as`, `t-key`, `t-set`, `t-value`,
`t-call` and `t-att-*` attributes (plus DOM slots `data-slot` and patch regions
`data-region`); there is no Vue/OWL runtime, WebSocket bus, or runtime source
compilation. Modifier evaluation is client-side only; onchange evaluation is
server-side through `OnchangeService` with three-layer ACL filtering.

### Component composition and template files (mandatory)

Every UI component MUST be built from composed lower-level components and MUST
render from an external template file:

1. **Composition over duplication.**
   - A high-level component (view, control panel, shell chrome, form section,
     chatter) owns layout and orchestration only; it MUST compose lower-level
     components (field components, search view, cog, child panels, mail
     components) instead of re-implementing or copy-pasting their markup and logic.
   - Parent templates declare child hosts as `<div data-slot="name"></div>`;
     the parent registers children with `this.add(child, "name")` and
     `Component.mountInto` / `mountChildren` mounts each child into its slot.
     `Component.patchHtml` MUST preserve live `[data-slot]` hosts across
     re-renders and MUST add, update or remove slot hosts to match the next
     template (including when `[data-region]` blocks are patched). A parent
     MUST NOT clear, replace or directly mutate a mounted child's DOM; props
     changes are delivered through `onWillUpdateProps` and child props are
     read-only.
   - Children receive inputs through `props` and `env` (services, registries)
     and MUST be independently mountable; they MUST NOT query parent DOM or the
     global `document`. Communication uses props callbacks, env services, or the
     event bus (`this.emit` / `this.on`).
   - A component used in two places MUST exist once as a reusable child component
     (or shared `t-call` partial), never duplicated. Inheritance is reserved for
     registry class contracts (views, field components, widgets, kanban board
     renderers); structural reuse uses composition.

2. **Template files.**
   - Every component with DOM output MUST declare `static get template()`
     referencing a `<t t-name="...">` template and MUST keep its markup in
     `addons/web/static/src/xml/*.xml` (web components, `web.<Component>`) or
     `addons/<name>/static/src/xml/*.xml` (addon components,
     `<addon>.<Component>`). Template files are declared in manifest `[assets]`
     (or legacy `data/assets.xml`) and registered into `runtime.templates` via
     `runtime.registerTemplates` before component scripts execute.
   - Components MUST NOT build their structural markup with JS string
     concatenation, template literals or `innerHTML`; `Component.html()` MUST
     render the declared template through `runtime.renderTemplate`. JS provides
     data, getters and helper fragments returned as `runtime.markSafe(...)` for
     `t-out` only for leaf inline content (text, badges, icons, formatted
     cells); lists, tables, forms, dialogs, buttons and any element carrying
     event or extension hooks MUST be template markup (`t-foreach`/`t-if`/
     `t-call` or child components), never HTML strings. Untrusted values are
     escaped with `t-esc`, `t-att-*` or `escapeHtml`. Inline `style`, `eval(`
     and `new Function` are forbidden by CSP.

3. **Template composition and extension.**
   - Split reusable markup into named partials invoked with `t-call` and
     parameterised with `<t t-set="name" t-value="..."/>` children; mark
     in-place patch blocks with `data-region="name"`. Keep template names and
     slot names stable because addons extend through them.
   - Extension points: (a) register a same-named `<t t-name="...">` template to
     override its markup (later-loaded addon templates replace the registration
     through `runtime.registerTemplates`), or subclass the component and
     override only `static get template()` to point at a new template; (b)
     insert or replace a child component through a `data-slot` host and
     `Component.add(child, "slot")`; (c) patch behaviour on the class prototype
     with `odoo.patch(Class.prototype, ...)`. Never fork an entire template or
     component to change one region.

```xml
<!-- addons/my_addon/static/src/xml/card.xml -->
<templates>
  <t t-name="my_addon.Card">
    <section class="o_card"><header data-slot="header"></header>
      <t t-call="my_addon.CardBody"><t t-set="label" t-value="title"/></t>
    </section>
  </t>
  <t t-name="my_addon.CardBody"><p t-esc="label"/></t>
</templates>
```

```js
class Card extends runtime.Component {
  static get template() { return "my_addon.Card"; }
  constructor(props, env) { super(props, env); this.title = props.title || ""; }
  onMounted() { this.add(new CardHeader(this.props, this.env), "header"); }
}
```

Current migration debt: views, field components and widgets, `AppsGrid`,
`MenuNav`, `TabBar`, `ViewSwitcher`, `UserMenu`, `Cog`, `ActionContainer`,
`MailActivities`, `MailDiscuss` and `MailChatter`
(`addons/mail/static/src/xml/mail_views.xml`) render from template files;
`runtime/shell.js` (`ShellOutlet`) still produces markup inside JS `html()`
methods and MUST be migrated to template files and child-component composition
when touched. `ActionContainer` renders `web.ActionContainer` and composes
`ControlPanel` and the active view through `[data-slot]` hosts.

### Field component and widget development convention

Field rendering uses two registries with different purposes, files and precedence:

| Concept | Registry / API | File | Key | Meaning |
| :--- | :--- | :--- | :--- | :--- |
| Field component | `runtime.fieldComponentRegistry` (`field_components`) / `runtime.fields.register(type, Class)` | `addons/web/static/runtime/fields.js` | field `type` (`char`, `text`, `html`, `boolean`, `selection`, `integer`, `float`, `date`, `datetime`, `many2one`, `one2many`, `many2many`, `monetary`, `geometry`) | Default behaviour and appearance of a field type |
| Widget | `runtime.widgetRegistry` (`fields`) / `runtime.widgets.registerWidget(name, Class)` | `addons/web/static/runtime/widgets.js` | arch `widget="..."` name (`boolean_toggle`, `priority`, `color`, `many2many_tags`, `monetary`, `percentage`, `email`, `phone`, `url`, `image`) | Forced override of the field component's behaviour and appearance |

Resolution order is fixed in `runtime.widgets.get(meta)`: explicit widget
override (`meta.widget` or arch `widget`) -> default field component for
`meta.type` (`runtime.fields.get(type)`) -> legacy plain-object widget entry ->
`runtime.fields.defaultComponent(type)` (`char` fallback). `runtime.widgets.html`,
`read`, `write` and `component` all resolve through `get`; `runtime.fields.*`
never consults widget overrides. `geometry` is registered as a default field
component from `runtime/map-view.js` (`FieldGeometry extends runtime.FieldComponent`).

File ownership and load order:

- Default field components, the `FieldComponent` base class and the `runtime.fields`
  API live in `addons/web/static/runtime/fields.js`; the widget override classes,
  `registerWidget` and the `formatters` registry (22 keys) live in
  `addons/web/static/runtime/widgets.js`.
- `widgets.js` consumes `runtime.fieldClasses` and `runtime.fields`, so
  `fields.js` MUST load before `widgets.js`: keep `static/runtime/fields.js`
  immediately before `static/runtime/widgets.js` in `manifest.toml`,
  `static/index.html`, `test/js/helpers.js`, `test/js/dom-harness.js`, and declare
  `data-deps="component,runtime.registry,runtime.fields"` on the
  `runtime.widgets` module in `data/assets.xml`.

Component class contract:

- Extend `runtime.FieldComponent` (or an existing default component) and declare a
  QWeb template through `static get template()`. Templates are named `web.<Component>`
  and declared in `addons/web/static/src/xml/web_views.xml`; the template object is
  mounted as a slot host by the view. Widget overrides normally subclass the matching
  default component and change only the template or behaviour (`boolean_toggle` ->
  `FieldBoolean`, `priority`/`color` -> `FieldInteger`, `percentage` -> `FieldFloat`,
  `email`/`phone`/`url`/`image` -> `FieldChar`, `many2many_tags` -> `FieldMany2many`,
  `monetary` -> `FieldMonetary`).
- Declare `static read(el)` returning the typed record value: `el.checked` for
  boolean, `Number(el.value)` or `null` when empty for integer/float/monetary,
  `parseIds(el.value)` for x2many, `Number(el.value)` or `null` for many2one ids.
  Provide `static write(el, value, meta)` when the DOM control needs a non-default
  write strategy; `FieldBinder` reads and writes records through these methods.
- `mountInto(container)` is called by the view; override `afterRender()` and
  `syncFromRecord()` to derive DOM state (classes, hidden inputs, link targets,
  stars, chips) and `updateProps(next)` for reactive changes. Components must not
  hold cross-instance state or query the global `document`.
- Template scope exposes getters `name`, `meta`, `options`, `record`, `value`,
  `readonly`, `required`, `placeholder`, `label`, `action`, `widget` and helpers
  `labelText()`, `textValue()`, plus component-specific helpers (`checkedAttr`,
  `optionsHtml`, `dateValue`, `hiddenValue`, `rows()`, `imageSrc`, `safeHref`).
- Rendering safety: escape every dynamic value through `escapeHtml` / `t-esc`;
  `t-out` emits trusted markup only when wrapped by `runtime.markSafe()`. Links must
  pass `safeHttpUrl`, image sources must pass `safeImageUrl`, and selection options
  must use `selectionOptions` (accepts flat lists and `[code, label]` pairs). Inline
  `style` attributes, `eval(` and `new Function` are forbidden by CSP.

Registration and extension:

- Register default field components with `runtime.fields.register(type, Class,
  options?)` (alias `window.jodooBridge.registerFieldComponent`, forced registry
  `sdk.registry.category("field_components")`); register widget overrides with
  `runtime.widgets.registerWidget(name, Class, options?)` (legacy alias
  `runtime.widgets.register` / `register("widget", ...)` / `window.jodooBridge.registerWidget`,
  canonical category `sdk.registry.category("fields")`). Never write a widget override
  into `fields.js` or a default field component into the `fields` widget category.
- Extend an existing class with `odoo.patch(Class.prototype, { ... })` and change
  behaviour through `this._super(...)`; replace appearance by subclassing the class
  and registering a new widget name.
- Relevant verification: registry mapping and template resolution in
  `test/js/runtime.test.js`, arch `widget` precedence and interactions (priority,
  color, many2many_tags, percentage, email, x2many edit) in
  `test/js/composition.test.js`, component-free sandbox compatibility in
  `test/js/app-contract.test.js`, and asset order/module dependencies in
  `test/jodoo/core/bdd/WebClientBddTest.java`.

## 8. Odoo-style `define` and `patch`

`addons/web/static/sdk/loader.js` adds the Odoo module/patch contract on top of
the semantic SDK, with no build step and no dynamic code generation:

- `odoo.define(name, deps?, factory)` registers a named module. `deps` defaults
  to `[]`; `factory(require)` receives the loader when `deps` is empty and the
  factory declares one argument, otherwise `factory(...deps)` receives resolved
  dependencies. Dependencies are resolved on first `require` in topological
  order; cycles raise `circular dependency`, unknown modules raise
  `unknown module`, duplicate definitions raise `module already defined`, and
  names containing `__` or `prototype`/`constructor`/`__proto__` are rejected.
- `odoo.require(name)` and `odoo.requireAll(names)` resolve registered modules.
- `odoo.patch(target, patchObj)` applies an ordered patch to an object or
  prototype (for example `web.fields.get("char")` or a renderer object). When
  both the existing and incoming values are functions, the patched function
  delegates to the previous layer via `this._super(...args)`; nested calls
  restore the prior `_super` binding in `finally`. Non-function keys are added
  or replaced. The return value is an `unpatchAll()` callback;
  `odoo.unpatch(target, key)` reverts the most recent layer for one key. Patch
  history is a per-target LIFO stack of property descriptors, so layered
  patches revert cleanly. `__proto__`, `prototype`, `constructor`, `__*` keys
  and non-extensible targets are rejected.
- `window.odoo` is always installed; `window.define` and `window.require` are
  installed only when absent, so a host AMD loader is not overwritten. The same
  functions are exported on `window.jodooSDK` and `window.jodoo`.

`app.js` registers the core web modules before loading addon assets:

| Module | Export |
| :--- | :--- |
| `web.app` | `window.jodoo` facade |
| `web.bus`, `web.rpc`, `web.session`, `web.actions` | SDK singletons |
| `web.registry` | `sdk.registry` (`field`, `renderer`, `action`) |
| `web.fields`, `web.renderers` | `runtime.widgets` (widget overrides, formatters and legacy field-component registration) and `runtime.viewRegistry`; default field components are exported by `runtime.fields` and `runtime.fieldClasses` |
| `web.onchange` | `sdk.OnchangeManager` |
| `web.runtime` | `window.jodooRuntime` |
| `web.shell` | `{ services, shell, theme, palette, drawer }` |
| `web.wasm` | `sdk.wasmDomain` WebAssembly kernel wrapper |
| `web.core` | `{ bus, client, session, actions, registry }` |

Field components and view renderers are classes (field components extend
`runtime.FieldComponent`; see §7 "Field component and widget development
convention"), so addon scripts extend behaviour by patching the class prototype
without replacing the registry entry:

```js
odoo.define("project.field_patch", ["web.runtime"], function (runtime) {
  odoo.patch(runtime.fieldClasses.FieldChar.prototype, {
    labelText() {
      const base = this._super();
      return base ? base + " (custom)" : base;
    }
  });
});
```

All bundles are declared in an Odoo-style `[assets]` table in `manifest.toml`,
including the `web` addon itself. Each key is a bundle name and its value is an
ordered list of paths; the extension selects the kind (`css`, `scss`, `js`,
`xml`), so neither the bundle nor the kind is hidden in the key:

```toml
[assets]
"web.assets_backend" = [
    "static/app.css",
    "static/sdk/bus.js",
    "static/src/xml/web_islands.xml",
    { directive = "include", path = "web.assets_common" },
]

"web.assets_common" = [
    "static/app.js",
]
```

Plain entries imply `append`; inline tables express any of the seven Odoo
directives with `directive`, `path` and optional `target` (relative to the
addon). Paths support `*` / `**` globs, expanded server-side in sorted order by
`AddonPackage.expandStatic`. `data/assets.xml` remains the declaration source of
`data-module` / `data-deps` module metadata and is used for asset children only
for addons without an `[assets]` declaration for that bundle. Addon assets are discovered from
**installed/enabled addons only** by `AddonPackage.assets` /
`AssetPipeline.addonManifestAssets`. They join `web.assets_backend` in install order
as validated `static/` resources, so content-addressed bundle versions,
`/web/assets/<bundle>/<version>/<i>.<kind>` routes, the `css`/`js`/`xml`
descriptor lists and `/web/bootstrap` asset descriptors all derive from one
install-state bundle rather than hardcoded module sets. JS entries also become
addon-scoped `<addon>.app.<slug>` module-manifest entries, so `EsModuleBundler`
places addon client components in the `web.app` ES-module bundle; template XML
is never treated as an executable module.

**Odoo 19 asset declarations and ordering**: `ir.asset` (in `IrDefs`) centrally
declares `name`, `bundle`, `directive`, `path`, `target`, `sequence` and `active`.
`AssetPipeline` reads the `[assets]` table (path lists and inline-table
directives), falls back to `data/assets.xml` children (`<link>`, `<script>` and
`<asset>` with `directive` / `target` attributes) for legacy addons, and collects
every active `ir.asset` row for the requested bundle. Every route (`manifest.json`, versioned files, `/web/sdk/*`,
`/web/webclient/qweb/`, `/web/bootstrap`, compiled products) resolves the same
record-aware bundle; `manifest.json` exposes `files` with the exact versioned
route and index of each asset. All **seven**
directives are supported: `append`, `prepend`, `before`, `after`, `include`,
`remove`, `replace`. `include` nests a child bundle's declarations, e.g.
`web.assets_common` holds `app.js`. Ordering is purely declarative: module
dependency level (addon install index), manifest declaration order, then
`ir.asset.sequence`; `before`/`after`/`remove`/`replace` targets must come from an
upper manifest or a lower sequence, otherwise assembly fails. The bundler
**does not** build a `odoo.define` dependency graph or topologically sort JS:
Odoo 19 resolves JS module dependencies through native ES modules / the browser
loader, and order mistakes surface as loader errors.

**Compiled products and template consumption**: `AssetBundleCompiler` reads the
physical files, compiles the SCSS subset (variables, nesting, `&` selector) to CSS,
applies conservative comment/whitespace minification to js/css and merges one
file per kind; `AssetAttachmentService` writes those products to public
`ir.attachment` rows and only rewrites `datas` when `AttachmentService.checksum`
changes. URLs carry the checksum (`.../compiled.<kind>?checksum=<hash>`) and
responses use immutable cache headers; `?debug=assets` serves unminified sources.
There is no local filesystem asset cache and LESS is not supported. XML is never
minified: `AssetBundleCompiler.qweb` concatenates the templates verbatim and the
`/web/webclient/qweb/<version>` controller serves them as one well-formed
`<templates>` document. `app.js` pulls that route
and registers `[t-name]` templates in `jodooRuntime.templates`, loads the compiled
CSS with its checksum URL, then loads addon JS descriptors so components see
their templates during registration.

With `web.app` bundles the SSR shell receives the same install-state
content through `ir.attachment`. Because the strict CSP forbids
`eval` and `new Function`, Odoo 18's `super.method()` syntax sugar (which relies
on compile-time rebinding) is **not** used: patches use the explicit
`this._super` protocol, matching the ordered function-layer chain of the Java
ORM and avoiding any runtime code generation.

## 9. Modern Shell, SSR/Islands and WebAssembly Kernel

The reference `odoo-client-sdk` contributes the compiler/runtime split, progressive shell
surfaces, DI service bus, smart-proxy/stateful-view separation, and a responsive modern
design system. `jodoo` reimplements those ideas under pure JDK 17 + zero third-party
dependencies and adds server rendering and a semantic WebAssembly kernel that the reference
project does not have.

**Progressive shell surfaces and DI**: `sdk/shell.js` provides DOM-free `ServiceContainer`
(lazy singleton or transient factories with dependency injection), `ShellRegistry`
(ordered contributions to `navbar`, `sidebar`, `controlPanel`, `searchPanel`, `workspace`,
`commandPalette`, `drawer`, and `statusBar`), `Skeleton`, and `EmptyState`.
`runtime/shell.js` owns the DOM-bound surfaces: `CommandPalette` (ranked command search
with keyboard navigation and no dynamic evaluation), `Drawer`, `Theme` (light/dark
persisted in local storage), and `ShellUi` (toolbar controls, keyboard shortcuts,
notifications, hydration bindings and dialogs). `runtime/navbar.js` implements the
OWS `NavBar` / `MenuDropdown` / `UserMenu` identity surface consuming `systray` and
`user_menuitems`. Application menus live directly in the navbar (`#nav.o_menu_sections_list`)
with horizontal items and dropdown subsections; the 9-dot app switcher opens
**Home** (Odoo's Home Menu), whose cards are the visible top-level menus. Home has
no navbar brand, breadcrumbs or menu sections: `ShellUi.setAppDrawer` puts
`o_home_menu` on the body, and the stylesheet hides those three regions while
keeping `.o_menu_systray` visible. `ControlPanel` shows `Create` / `Edit` in read mode and `Save` /
`Discard` in edit mode, `Cog` splits `Print` (Print PDF, bound reports) from `Actions`
(duplicate, export, unlink, archive, unarchive, `cogRegistry` extensions and backend
`binding_model_id` actions) with multi-record selection via `active_ids`, and `SearchView`
offers persisted Favorites (`/web/action/bindings` exposes model-bound actions and reports).
**Select → Act** is the webclient's first UX principle: record objects are selected before
acting on them. With an empty selection, `Edit` is disabled and the cog hides `Print PDF`,
`Export`, `Delete`, `Duplicate`, archive/unarchive, bound reports and `cogRegistry` extensions;
`Create` stays available because it produces a new object, and model-bound context actions
may resolve their own domain without a selection. Checking rows highlights them and emits
`selection-change`, which enables those controls and passes `active_ids` to record methods,
CSV export and bound actions. Form and kanban object buttons already act on their displayed
record. Layout follows Odoo's control panel ownership: the navbar shows the active
application, the control panel owns breadcrumb, `Create`/`Edit`/`Save`/`Discard`, pager, cog,
live search/facets and the icon view switcher; list rows expose arch object buttons on hover
without a second toolbar or pager, and the content sheet is full width. `ActionContainer.openForm`
opens standard forms as Odoo inline form sheets inside `#content` (`o_form_sheet_bg` / `o_form_sheet`),
with statusbar action buttons, control-panel `Save`/`Discard`, a two-segment breadcrumb and a hidden
pager; saving or discarding returns to the underlying list view. Only `target=new` actions such as
My Profile keep the `#modal` dialog. `app.js` routes `ir.model*` create/write/unlink through
`MetaAdmin` so edits from the meta model menus evolve registry declarations atomically. `app.js` registers the core services
(`bus`, `rpc`, `session`, `actions`, `search`, `displayNames`, `theme`, `commandPalette`,
`drawer`, `wasmDomain`), composes `runtime.ShellUi`, and uses skeletons and empty states
in the workspace. `app.css` uses Odoo Community Edition's single brand blue-purple (`#71639E`, `$o-community-color`) palette rather than
Enterprise purple (`#714B67`) or teal (`#017E84`), and defines CSS variables for both
themes, focus-visible outlines, responsive navbar menus, overlay/palette/drawer,
skeleton shimmer with `prefers-reduced-motion`, and ARIA-compatible status regions. The
CSP shell has no inline `<style>`, inline `<script>` or generated inline `style` attributes: menu indentation and the 12-colour palette swatches use `data-depth`/`data-value` rules in `app.css` so `style-src 'self'` holds.

**SSR skeleton and islands**: `SsrRenderer` renders the `/web` first screen on
the server: app launcher cards, menu tree, crumb, status, and (when `?model=` is
present) an ACL-filtered record table with view descriptors and AOT IR. Model
and field access rules are evaluated through the caller's `Env`; system IR
descriptors are read as root and business records are read with the caller's ACL.
Dynamic strings are HTML-escaped, and the initial state is embedded in an inert
`<script type="application/json" id="jodoo-hydration">` block whose JSON escapes
`<`, `>`, `&`, U+2028 and U+2029 so no `</script>` breakout is possible. The
payload carries the qweb route, checksum-carrying compiled URLs, island
descriptors and first-screen data.

`app.js` reads that state, so the first screen needs no `/web/session` or
`/web/bootstrap` round trip. The backend webclient is a CSR SPA: after the first
screen, interactions exchange JSON only and the client owns all view updates.
OWL has no hydration: mounting clears its container and inserts freshly rendered
DOM. The handoff therefore follows **islands**: the SSR page keeps its static
regions (enhanced by `ui.bindHydratedDom()` plain DOM bindings) and reserves
empty `data-island` / `data-template` placeholders. `runtime.mountIsland` renders
a registered QWeb template into each placeholder from scratch, with a reactive
effect driving local updates: island state reads `shellStore.get("generation")`
and generation changes go through `shellStore.set`, so the tracked key re-renders
the island; static regions are never claimed by the component framework. Website/portal-style SEO pages may still use server-side QWeb
rendering, but no node-level hydration is claimed. If SSR fails (for example on an
access error), the payload records `error` and the client falls back to the
normal bootstrap path.

**Browser-verified menu and field contracts**: `MenuService.loadMenus` returns Odoo's
`{root: "root", menus: {...}}` envelope; `SsrRenderer.renderNav` unwraps it and
`MenuTree.normalize` flattens it during hydration and bootstrap so both server-rendered
navigation and `MenuNav` render actionable menus. `WebApp.apps` derives the app switcher
from `MenuService.loadMenus`: every child of the `root` menu is one application, in
sequence order, carrying its menu id (`id` / `menuId`), `name`, `xmlid`, `actionModel`,
`actionId`, `webIcon` and `webIconData`. Group-filtered or inactive menus are already
excluded by `MenuService`, so the grid obeys the caller's ACL; the `ir.module.module`
catalog and `application = true` flags do not decide which apps exist. `ShellUi.selectApp`
sets the current app from that descriptor, then `MenuTree.firstActionableItem` resolves the
app's first action, matching Odoo's `menuService.getCurrentApp()` / app selection.
`ModelIntrospector.fieldsGet` exposes `selection`, `default`, `comodel`, `inverse`, and
`related` so browser widgets render complete options and new forms preselect field defaults;
`runtime/fields.js` accepts both flat selection value lists and `[code, label]`
pairs (`selectionOptions`).

**`apps/web-client` absorption**: `runtime/shell.js` defines
`SHELL_SURFACES` and `CORE_SHELL_SURFACES`, an ordered `shellSurfaceRegistry`
with core surfaces declared as `native` before the bridge flushes queued addon
overrides, `missingCoreShellSurfaces()` as the progressive takeover gate, and
`ShellOutlet` bound by `installShellOutlets` to the eight `[data-shell-surface]`
regions of `index.html`. Native surfaces leave the existing DOM untouched, addon
surfaces take over the region by sequence, and unimplemented surfaces render a
`data-surface-fallback` notice with `data-fallback-reason` and a manual handoff
link. `resolveViewSurface` (`tree` -> `list`) and `resolveClientActionSurface`
drive view/action fallback notices; `buildFallbackUrl`, `isFallbackRequested` and
`handoffToFallback` carry the `webclient=core` marker with a 5-second session
loop guard. `app.boot()` blocks takeover entirely when a core surface is missing.
`NotificationCenter` tracks typed unread entries with `markAllAsRead` / `clearAll`,
and `extractSessionState` normalizes company, currencies, user context, CSRF token
and `home_action_id` from `/web/session`. `WebApp` emits `X-WebClient-Shell: jodoo`,
an HTTP `Content-Security-Policy` with `frame-ancestors 'self'`,
`X-Content-Type-Options: nosniff`, `Cache-Control: no-store` for shell/API responses
and `Cache-Control: no-cache` for static assets. `runtime/menu.js` provides
`MenuTree`, which parses Odoo's flat menu map into apps, subsections, actionable
items and action-id lookups; `app.js` uses it for `menu_id` hash deep links.
`runtime/bridge.js` installs `window.jodooBridge` with `_queue` flush,
field/view/renderer/action/formatter/shell-surface registration, bus event helpers,
action handler registration, `doActionButton`, and shell surface/view/action
resolution plus `fallbackToNative`, mirroring the bridge on `window.odoo.webclient`
when present. `app.js` debounces `#search-input` by 300 ms before updating
`SearchManager` and refreshing the active view, emits `download` events for CSV
export, and renders a notification history drawer.

**WebAssembly kernel**: `WasmAssembler` and `WasmKernelGenerator` in
`src/jodoo/core/web/wasm/` build a 700-byte WebAssembly MVP binary purely with JDK 17 at
build time (`host/WasmBuild.java`, run by `run-tests.sh` and `run-server.sh`). The checked-in
`addons/web/static/wasm/domain.wasm` is byte-identical to the generator output and exports
`memory`, `eval_leaf`, `combine` and `prefix_eval`. `prefix_eval` evaluates Odoo flat prefix
domains over integer-encoded record fields in linear memory with a bounded 32-frame explicit
stack, returning `1` (true), `0` (false) or `-1` (malformed input). `/web/wasm/domain.wasm`
serves it as `application/wasm`. `sdk/wasm.js` validates and instantiates the binary
asynchronously; `sdk.Domain.evaluate` prefers the kernel for numeric/boolean prefix domains
and falls back to the pure JavaScript evaluator for unsupported operators, strings, missing
fields, or environments without WebAssembly. No WebAssembly compilation or code generation
happens in the browser or at request time.

**Layering, composition and componentization**: the browser app is organized as
`sdk` (semantic/protocol core) -> `runtime` (composable stores, component tree,
shell chrome and view components) -> `app.js` (assembly, services and routing).
`runtime/store.js` provides `Store`, `ComposedStore`, `ViewStore` and `AsyncGate`:
shell state and per-view records are separated, `ViewBuilder` creates an isolated
`ViewStore` per mounted view, and one scoped `AsyncGate` governs view loads,
view render tokens and `/web/dataset/onchange` stale-response protection.
`runtime/component.js` adds child component composition (`add` / `mountInto` /
`mountChildren`), declarative event delegation (`delegate`) and region-wise
`patchHtml` that updates `[data-region]` blocks without clobbering `[data-slot]`
child hosts. `runtime/chrome.js` composes `AppsGrid`, `MenuNav`, `TabBar` and
`ViewSwitcher` as child components under `ShellChrome`, so `app.js` no longer
renders shell chrome with `innerHTML` or rebinds tab and switcher listeners.
`runtime/fields.js` accepts `options.action` in `componentProps` so form controls
declare their `data-action` natively instead of relying on regex patching in
`FormView`.

**Declarative automatic reactivity and two-way field binding**: `sdk/reactive.js` supplies a DOM-free reactive core (`key`, `track`, `trigger`, `effect`, `computed`, `batch`, `untrack`, `toRaw`, `reactive`, `flush`). Dependencies are collected per-key during effect execution, automatically unsubscribed on every re-run and on disposal, and flushed in bounded microtask rounds so cascading `computed` values settle together without infinite loops. `RecordProxy` and `Store` expose field-level reactive keys (`get` tracks, `set`/`setSilent`/`patch`/`discard` trigger), so effects depend only on the fields they actually read. `runtime/component.js` adds `useState`, `useComputed`, `effect` and an automatic render effect (opt out with `static get autoRender() { return false; }`); all effects are disposed on `unmount`. `sdk/orm.js` `RecordProxy.subscribe(listener)` emits
`(record, field)` on `set`, `setSilent`, `discard` and `read`, while
`registerOnchange` keeps its narrower server-onchange semantics (no recursion
from `setSilent`). `runtime/widgets.js` exposes `write(el, value, meta)` alongside `read`, resolving the
effective field component (widget override or type default) and delegating to its
`static read` / `static write`, with checkbox, x2many JSON hidden input and scalar
control fallbacks.
`runtime/binding.js` `FieldBinder` binds a form root to its `RecordProxy` with declarative effects: `input`/`change` events write DOM values into the record (with array-equality guards), one reactive effect keeps all `[name]` controls in sync, and `data-bind-text`, `data-bind-visible`, `data-bind-hidden`, `data-bind-value` and `data-bind-attr` attributes bind Odoo expression ASTs against reactive record fields. `FormView` installs one `FieldBinder` per mounted record, rebinds after re-renders, drives `invisible`/`readonly`/`required` modifiers through a single reactive effect (`bindModifiers`) with no manual `refreshModifiers()` orchestration, and disposes everything on unmount. Because `FormView` opts out of whole-form auto render, fine-grained DOM updates preserve node identity and input focus.
The three-layer boundary is strict: `sdk` never touches `document`, `DOMParser`,
`localStorage` or `sessionStorage`; `runtime` owns every DOM component, the OWS
`View` / `WithSearch` / `Controller` stack, `ActionContainer` / `ControlPanel` /
`Cog`, `ShellUi`, and `RuntimeRegistry` adapters over the one canonical
`sdk.registry`; `app.js` is limited to instantiation, service assembly, routing
and hydration. `test/js/composition.test.js` and `test/js/app-contract.test.js`
execute these contracts in the zero-dependency DOM harness.

(**`ir.actions.report`**): `ReportService` renders `ir.ui.view` `qweb` templates
over real records from `ir.actions.report` actions (or a template name/xmlid), supporting
`t-esc`, `t-field`, `t-if` with comparisons, `t-foreach="docs"` / `"records"`, `t-as` and
`t-att-*`, plus HTML escaping, selection labels and `print_report_name` evaluation
(`'Task - %s' % (object.name)`). Output formats are `qweb-pdf`, `qweb-html` and
`qweb-text`; `attachment_use` persists generated documents as `ir.attachment` rows bound
to the source record. The `/web/action/report` JSON route returns `{ url, filename,
mimetype, size }` for the SDK `ActionManager` and cog Print group, and raw documents are
served from `/report/{pdf,html,text}/{report_name}?ids=...` with `Content-Disposition`
headers. `addons/project/data/project_reports.xml` binds QWeb PDF and HTML report actions to
`project.task` through `binding_type=report`.

**PDF rendering (`PdfRenderer`)**: matching Odoo's split between QWeb report generation
and PDF conversion, `ReportService` resolves a `PdfRenderer` SPI instead of writing PDF
bytes inline. `WkHtmlToPdfRenderer` drives patched `wkhtmltopdf` (the same external engine
Odoo uses) over stdin/stdout with no temp files, `--disable-javascript`,
`--disable-local-file-access`, `--disable-external-links`, bounded HTML/PDF/stderr sizes
and a 30 s process timeout, so HTML/CSS format, table layout, `@media print`,
`page-break-*` and header/footer page numbering are honoured. `MinimalJdkPdfRenderer`
keeps a zero-dependency plain-text PDF 1.4 fallback so the core runs without an engine.
Selection is controlled by the `ir.config_parameter` `report.pdf.renderer` (or system
property `jodoo.report.pdf_renderer`, override path `jodoo.report.wkhtmltopdf`): `auto`
(default) prefers `wkhtmltopdf` when available and falls back to `jdk-minimal`,
`wkhtmltopdf` requires the engine explicitly, and `jdk-minimal` forces the fallback.
Neutralized databases (R34) always use `jdk-minimal` and never spawn an external process.
`report.paperformat` and `ir.actions.report.paperformat_id` carry page size (`A3`/`A4`/
`A5`/`Letter`/`Legal`/`Tabloid`), orientation, margins, header/footer text and
`print_background`; values are allowlisted and bounded before reaching the CLI.

**Client actions (`ir.actions.client`)**: `ActionService` validates `tag`, `context`,
`params` and `res_model` and exposes `params` as a parsed dict in `/web/action/load`
and `/web/action/bindings` descriptors (alongside Odoo's `target`, `context` string,
`tag`, `res_model`, `help` and `path`). `ActionManager.executeClientAction` resolves
the tag through `registry.category("actions")` (`contains`/`get`, OWS WCR-ACTION-005),
normalizes `context` and parses bounded `params` (dropping prototype keys), and passes
the resolved component through the dispatcher context. `app.js` mounts registered
components (`window.jodooComponents.register`) with the normalized dicts and honours
Odoo `target`: `current` (tab), `new` (Odoo dialog in `#modal`), `fullscreen` (hides
navbar/tabs/control panel via `o_client_fullscreen`) and `main` (replaces the tab
stack); unknown tags hand off to the shell fallback surface.
