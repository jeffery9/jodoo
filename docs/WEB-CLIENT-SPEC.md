# Web Client Specification

This document specifies the normative semantics of the jodoo browser web client: the module, registry, patch and service substrate; the client application shell, its layout and components; and the Menu, Action, View and View Arch systems. It is modelled on the Odoo Web Client Specification (OWCS) so that addons written against Odoo's identity surface find the same addressing points, while recording where jodoo deliberately differs.

## Preamble

### P1. Scope

The web client is delivered in three layers that run in one page and address each other by load order:

| Layer | Location | Role |
| :--- | :--- | :--- |
| Semantic SDK (DOM-free) | `addons/web/static/sdk/*.js` | Registry, module loader, patch, action manager, arch compiler, modifiers, search manager, RPC, ORM records, onchange, bus, reactive primitives, service/shell registries. Attaches to `window.jodooSDK`. |
| Component runtime | `addons/web/static/runtime/*.js` | Component base class, stores, view stack, built-in views, widgets, formatters, shell chrome, shell UI, addon bridge. Attaches to `window.jodooRuntime`. |
| Application composition root | `addons/web/static/app.js` | Service and registry wiring, session bootstrap, hash routing, action dispatcher, asset loading, island mounting, realtime bus. |
| Backend | `src/jodoo/core/web/WebApp.java`, `WebClientProtocol.java`, `SsrRenderer.java`, `src/jodoo/core/ir/ViewService.java`, `ViewIrCompiler.java`, `ActionService.java`, `MenuService.java` | Routes, payloads, view inheritance, action/menu descriptors: `WebApp.handle` `src/jodoo/core/web/WebApp.java:120`, `WebClientProtocol.handle` `src/jodoo/core/web/WebClientProtocol.java:67`. |

The rules below constrain the browser client and the backend payloads it consumes. They do not constrain visual styling, layout CSS classes beyond the documented `data-action`/`data-region`/`data-shell-surface` hooks, or the Odoo 20.0 OWL implementation, which jodoo does not use.

### P2. Normative language

`MUST`, `MUST NOT`, `SHOULD`, and `MAY` carry their RFC 2119/8174 meaning. Each requirement has a stable `JWC-<AREA>-NNN` identifier and, where it corresponds to an OWCS requirement, the OWCS `WCR-*` identifier it realises. A trailing "(implementation difference)" marks a point where jodoo intentionally departs from OWCS; the departure is normative for jodoo.

### P3. Architecture and identity surface

The SDK MUST stay DOM-free: it is loaded before the runtime and must not reference browser globals. The runtime injects DOM facilities explicitly: `ArchCompiler.setParser` (`addons/web/static/runtime/index.js:8`), `SessionManager.setStorage` and `SearchManager.setStorage` (`addons/web/static/runtime/index.js:13-16`). `test/js/app-contract.test.js` enforces this separation together with the strict CSP declared in `addons/web/static/index.html:7` (`default-src 'self'; style-src 'self'; script-src 'self'; img-src 'self' data:; connect-src 'self'`).

Addressable identity surface (preserved across additive or shell-replacement changes):

- `window.jodooSDK`, `window.jodooRuntime`, `window.jodoo`;
- `odoo.define`, `odoo.require`, `odoo.patch`, `odoo.unpatch` from the SDK module loader (`addons/web/static/sdk/loader.js:368`);
- registry categories named in §1.2 and their keys;
- class identities `Component`, `View`, `WithSearch`, `Controller`, `Renderer`, `ArchParser`, `NavBar`, `MenuDropdown`, `UserMenu`, `Cog`, `ControlPanel`, `ActionContainer`, `SearchView`, the built-in view classes, `ShellUi`, `MenuTree`, `Registry`, `ActionManager`, `ModuleLoader`, `SearchManager`, `ShellChrome`;
- service names in the service container (`addons/web/static/app.js:31-43`) and the `data-shell-surface` layout slots in `addons/web/static/index.html:11-44`.

### P4. Identity versus presentation

A conforming shell MAY replace the markup inside documented surface slots and the visual appearance of views. It MUST NOT rename or remove the class identities, registry keys, service names, or data attributes above. View presentation (`addons/web/static/runtime/*-view.js`) is replaceable through view descriptions and `Renderer`; view stack addressing (`View` → descriptor → `Controller` → `WithSearch`, `js_class` keys, `descr.props`) is not, mirroring OWCS §8.1.

### P5. Evidence standard

Every normative statement cites the implementation in `addons/web/static/` or `src/jodoo/core/`. File paths are repository-relative. Statements describe the current implementation; they are not claims about Odoo 20.0 beyond the explicitly cited OWCS alignment points. Verification lives in the JavaScript suite (`test/js/*.test.js`, run by `./run-js-tests.sh`) and the Java suite (`./run-tests.sh`); `features/webclient.feature` carries the behavioural scenarios.

---

## 1. Module, Registry, Patch and Service Semantics

### 1.1 Module loader

`ModuleLoader` (`addons/web/static/sdk/loader.js:26`) provides `define(name, deps, factory)`, `defineInAddon`, `defineAsync`, `require`, `requireAll`, `requireAsync`, `requireAllAsync`, plus the global free functions `patch`, `unpatch`, `unpatchAddon`.

**JWC-MODULE-001 — validated definitions.** `define` MUST reject a non-string/invalid name (`NAME = /^[A-Za-z_][A-Za-z0-9_./-]*$/`), a non-array `deps`, a dependency whose name fails validation, or a non-function `factory` with an error (`addons/web/static/sdk/loader.js:36-47`).

**JWC-MODULE-002 — duplicate names rejected (implementation difference).** `define` MUST throw `module already defined: <name>` when the name is already registered, and MUST enforce the `MAX_MODULES` and `MAX_PATCH_TARGETS` bounds (`addons/web/static/sdk/loader.js:44-46`). OWCS `WCR-MODULE-001` specifies ignoring duplicates; jodoo treats a duplicate as a hard error so addon bundles cannot silently mask one another.

**JWC-MODULE-003 — dependency order and cycle detection.** `require` MUST resolve every dependency before executing the factory, MUST throw `unknown module: <name>` for a missing dependency, and MUST throw `circular dependency involving <name>` while a module is in the `resolving` state (`addons/web/static/sdk/loader.js:103-121`). A factory failure MUST restore the module to `registered` so a retry is possible.

**JWC-MODULE-004 — addon-scoped resolution.** `defineInAddon` MUST register under `<addon>.<name>` and `resolveName` MUST prefer an exact registered name, then an importer-prefixed name, then `<addon>.<name>` (`addons/web/static/sdk/loader.js:66-99`). `patch(target, patchObj, addon)` MUST tag each layer with the addon and return an `unpatchAll()` closure; `unpatchAddon(addon)` MUST revert every layer owned by that addon in reverse order (`addons/web/static/sdk/loader.js:284-360`).

**JWC-MODULE-005 — `_super` chain.** A patched method MUST receive a `this._super(...args)` that invokes the immediately prior implementation with the same target, MUST restore any previous `_super` in a `finally` block, and MUST revert to the recorded original descriptors when the returned `unpatchAll()` runs (`addons/web/static/sdk/loader.js:300-330`). Patched properties on a class prototype are defined with `enumerable: true` in jodoo, whereas OWCS `WCR-PATCH-004` requires non-enumerable prototype patches (implementation difference). String second arguments are rejected by the generic target/object validation (`invalid patch object`), matching `WCR-PATCH-003` in effect.

`window.odoo` is installed unconditionally; `window.define` and `window.require` are installed only when absent (`addons/web/static/sdk/loader.js:360-380`).

### 1.2 Registry

`Registry` (`addons/web/static/sdk/registry.js:7`) stores keyed values with metadata `{sequence, order}` and emits `UPDATE` events.

**JWC-REGISTRY-001 — key validation.** `add` MUST reject non-string keys, the keys `__proto__`, `prototype`, `constructor`, any key starting with `__`, and null/undefined values (`addons/web/static/sdk/registry.js:16-26`).

**JWC-REGISTRY-002 — sequence default and ordering.** A missing `sequence` MUST default to `50`. `getEntries()` MUST order by ascending sequence and, for equal sequence, by insertion order (`addons/web/static/sdk/registry.js:21,60-66`).

**JWC-REGISTRY-003 — overwrite emits UPDATE (implementation difference).** Re-adding an existing key MUST overwrite the value, MUST reset its sequence/order metadata, and MUST emit `UPDATE` with `{key, created}` (`addons/web/static/sdk/registry.js:22-29`). OWCS `WCR-REGISTRY-001/003` require rejecting duplicates unless `force` is set and preserving the prior sequence; jodoo's registry accepts last-write-wins because addon loaders and the bridge rely on idempotent re-registration. `get` MUST return `null` for a missing key instead of throwing (OWCS `WCR-REGISTRY-006` differs).

**JWC-REGISTRY-004 — stable categories and canonical aliases.** `Registry.category(name)` MUST return the same instance for the same name for the lifetime of the page (`addons/web/static/sdk/registry.js:73-76`). The canonical categories are `field`, `fields`, `view`, `views`, `renderer`, `renderers`, `action`, `actions`, `actionHandlers`, `error_handlers`, `systray`, `user_menuitems`, `services`, `formatter`, `formatters` (`addons/web/static/sdk/registry.js:79-97`).

**JWC-REGISTRY-005 — UPDATE notification.** `add` and a successful `remove` MUST notify every listener registered through `addEventListener("UPDATE", fn)`; a throwing listener MUST NOT corrupt registry state (`addons/web/static/sdk/registry.js:36-53,67-74`). Listeners receive the registry as `registry` in the event object.

`RuntimeRegistry` (`addons/web/static/runtime/registry.js:7`) adapts the SDK registry for the browser runtime: `find`, `sequenceOf`, `get`, `has`, `keys`, `getEntries`, and `clear`. `add(name, item, {force})` treats `force` as opt-out (`force === false` skips an existing key; default overwrites), and `get` of a missing key throws `<label> entry not found: <name>`. The exported registries are `componentRegistry("runtime.components")`, `viewRegistry("runtime.views")`, `widgetRegistry("fields")`, `rendererRegistry("renderers")`, `actionRegistry("actions")`, `viewWidgetRegistry("view_widgets")`, `errorHandlerRegistry("error_handlers")`, `formatterRegistry("formatters")`, `cogRegistry("cog_actions")` (`addons/web/static/runtime/cog.js:7`), and `shellSurfaceRegistry("shell_surfaces")` (`addons/web/static/runtime/shell.js:34`).

### 1.3 Services and environment

Services are resolved through `ServiceContainer` (`addons/web/static/sdk/shell.js:20`): `register(name, factory, {singleton})` (singleton by default), `get(name)` (must throw `unknown service: <name>` when absent), `has`, `names`, `unregister`, `clear`. Names obey the same blocked-name validation as registry keys.

**JWC-SERVICE-001 — single service container.** The application MUST register its core services once in the composition root (`addons/web/static/app.js`) and expose them as `env.services` (`sdk.services`, `addons/web/static/sdk/shell.js:123`), including `gate`, `bus`, `rpc`/`client`, `session`, `actions`, `search`, `displayNames`, `onchange`, `theme`, `commandPalette`, `drawer`, and `wasmDomain`. Components receive `env` in `constructor(props, env)` and access `env.get(name)` (`addons/web/static/runtime/component.js:29`). Unlike OWCS `WCR-SERVICE-001..005`, jodoo does not run an asynchronous layered startup; services are constructed lazily by `get` on first use.

**JWC-SERVICE-002 — shell registry surfaces.** `ShellRegistry` (`addons/web/static/sdk/shell.js:54`) accepts only the surfaces `navbar`, `sidebar`, `controlPanel`, `searchPanel`, `workspace`, `commandPalette`, `drawer`, `statusBar`; `register(surface, key, handler)` MUST reject unknown surfaces, invalid keys, and non-function handlers, and `render(surface, context)` MUST return an array of handler results in registration order (`addons/web/static/sdk/shell.js:58-80`). The runtime `chrome.*` surface identifiers in §2 are a separate progressive-shell registry described in JWC-SHELL-003.

---

## 2. Client Application: Components, Layout and Shell Surfaces

### 2.1 Component model

`runtime.Component` (`addons/web/static/runtime/component.js:16`) is the DOM-bound base class for every runtime widget. It is not OWL: there is no compiled template language and no `eval`; rendering is string HTML produced by `html()` and applied through `patchHtml`.

**JWC-COMPONENT-001 — lifecycle.** Construction MUST accept `(props, env)`, initialize reactive `state` and per-instance registries (event listeners, children, delegates, effects). `mount(container)` MUST wrap the container in `<div class="jodoo-view jodoo-view-<viewType>">` and delegate to `mountInto(wrapper)`; `mountInto(container)` MUST bind delegated events, install children, call `onMounted()`, install the render effect unless `static get autoRender()` returns `false`, then mount children (`addons/web/static/runtime/component.js:143-176`). `unmount()` MUST unmount children, call `onWillUnmount()`, dispose the render effect, effects, and subscriptions, unbind events, and remove the element (`addons/web/static/runtime/component.js:181-198`).

**JWC-COMPONENT-002 — render and patch.** `renderNow()` MUST execute `patchHtml(this.html())` (`addons/web/static/runtime/component.js:136-141`). `patchHtml` MUST replace only changed `[data-region]` blocks and preserve existing `[data-slot]` hosts so nested mounted components keep their DOM (`addons/web/static/runtime/component.js:98-130`). `setState(patch)` MUST re-render while mounted. `effect(fn)` MUST bind a reactive effect to the component lifecycle.

**JWC-COMPONENT-003 — event delegation.** A component MUST dispatch DOM events only through explicit bindings and delegated `[data-action]` handlers on `click`, `change`, `input`, and `keydown` (`addons/web/static/runtime/component.js:203-260`). A delegated match MUST call `onAction(action, event, target)` when defined, otherwise `this[action](event, target)`; `delegate(type, selector, handler)` registers additional selector handlers.

**JWC-COMPONENT-004 — children and slots.** `add(child, slot)` MUST mount `child` into the host matching `[data-slot="<slot>"]`, or the default host when no slot is given (`addons/web/static/runtime/component.js:51-58`). All markup text MUST pass through `escapeHtml` (`addons/web/static/runtime/component.js`/`runtime/shell.js` export) and no template may emit inline styles, inline scripts, `eval`, `new Function`, or external URLs.

### 2.2 Stores and concurrency gates

**JWC-STORE-001 — store semantics.** `Store` (`addons/web/static/runtime/store.js:9`) exposes `get(key)`, `set(key, value)`, `patch(values)`, `subscribe(listener)`, and `emit`. `get` MUST be reactive for registered keys; `ComposedStore` MUST read the first source that has the key and propagate disposal. `ViewStore` (`addons/web/static/runtime/store.js:124`) MUST initialize `{records: [], total: 0, expandedGroups: new Set(), calendarMonth: null}`. `AsyncGate` (`addons/web/static/runtime/store.js:136`) MUST provide `next(scope)`, `current(scope)`, `isCurrent(scope, token)`, and `reset(scope)`; every asynchronous view refresh MUST validate its token through `AsyncGate` plus its own render token before committing state (`isCurrentToken`, `addons/web/static/runtime/view.js`).

### 2.3 Application layout and surfaces

The shell page `addons/web/static/index.html` defines the fixed layout slots, each tagged with `data-shell-surface`:

| Slot | Element id | Surface | Content |
| :--- | :--- | :--- | :--- |
| Navbar | `#apps-toggle`, `#crumb`, `#navbar-breadcrumbs`, `#nav`, `#systray`, `#user-menu`, `#status`, `#uid` | `chrome.navbar`, `chrome.user_menu`, `chrome.status_bar` | App switcher button, brand breadcrumb, menu sections, systray, user menu, status |
| Tabs | `#tabs` | (none) | Open action tabs (`TabBar`) |
| App drawer | `#apps` | `chrome.app_switcher` | `AppsGrid` applications |
| Control panel | `#search-bar` | `chrome.control_panel` | `ControlPanel` (`#view-switcher` is appended at runtime) |
| Workspace | `#content` | `chrome.workspace` | Active view or inline form |
| Dialog | `#modal` | `chrome.dialogs` | Modal client actions and dialogs |
| Command palette | `#command-palette` | `chrome.command_palette` | `CommandPalette` |
| Drawer | `#drawer` | `chrome.drawer` | `Drawer` details/notifications |
| Notifications | `#notifications` | (none) | Toast host |
| Islands | `#islands` | (none) | Server-rendered island placeholders |

**JWC-SHELL-001 — surface identifiers.** The runtime MUST recognise `SHELL_SURFACES` `chrome.navbar`, `chrome.app_switcher`, `chrome.control_panel`, `chrome.workspace`, `chrome.dialogs`, `chrome.status_bar`, `chrome.command_palette`, `chrome.drawer`, `chrome.user_menu`, `chrome.login_portal`; the core set is `navbar`, `app_switcher`, `control_panel`, `workspace`, `dialogs` (`addons/web/static/runtime/shell.js:8-24`). `registerCoreShellSurfaces()` MUST register every surface as `{label: "jodoo core " + id, native: true}` at sequence 0 on module load (`addons/web/static/runtime/shell.js:65-71`).

**JWC-SHELL-002 — surface registry resolution.** `registerShellSurface(id, entry, options)` MUST accept a function or an object `{native: true}` / `{render}` / `{html}`, and `resolveSurface(id)` MUST take the last registered entry by sequence (`addons/web/static/runtime/shell.js:36-58`). `renderSurface(id, context)` MUST return `null` for `{native: true}`, call the function or `entry.render`, or return `entry.html` (`addons/web/static/runtime/shell.js:59-64`).

**JWC-SHELL-003 — `ShellOutlet` behaviour.** `ShellOutlet` (`addons/web/static/runtime/shell.js:193`) MUST mount into its assigned container and set `dataset.shellActive` to `native` when the resolved surface is native, `addon` when it renders addon markup, `fallback` when no surface resolves, and `inactive` on unmount. When no surface resolves it MUST render `fallbackNoticeHtml(surface, reason, url)` with `data-surface-fallback`, `data-fallback-reason`, and a safe link to the core shell (`addons/web/static/runtime/shell.js:178`). `installShellOutlets(env, context)` MUST create and mount one outlet per `[data-shell-surface]` node in the document (`addons/web/static/runtime/shell.js:306`).

**JWC-SHELL-004 — fallback handoff.** `buildFallbackUrl(request, env)` MUST preserve the fragment, add `webclient=core`, and optionally `surface`, `reason`, `view_type`, rewriting client-action paths to `action-<id>` on `/odoo`, `/web`, or scoped-app prefixes (`addons/web/static/runtime/shell.js:120`). `handoffToFallback` MUST install a 5-second `sessionStorage` loop guard keyed `jodoo_shell_fallback:` and MUST report one of `already-core`, `loop-guard`, `navigation-unavailable`, or `navigated` without navigating twice (`addons/web/static/runtime/shell.js:142`). `safeHref` MUST reject any scheme, `//`, and backslashes (`addons/web/static/runtime/shell.js:171`).

**JWC-SHELL-005 — missing core surfaces.** If any core surface lacks a registration at page start, the composition root MUST render a fallback notice and hand off to the core shell instead of mounting a partial shell (`addons/web/static/app.js:777-779`).

### 2.4 Chrome components and layout composition

**JWC-CHROME-001 — `ShellChrome` regions.** `ShellChrome` (`addons/web/static/runtime/chrome.js:307`) MUST own exactly four region components — `AppsGrid`, `MenuNav`, `TabBar`, `ViewSwitcher` — and MUST expose `mount(hosts)` (`apps`, `nav`, `tabs`, `viewSwitcher`), `refresh()` (re-render every region), and `unmount()`. The composition root MUST mount it once against the index slots (`addons/web/static/app.js:190-217`).

**JWC-CHROME-002 — applications grid.** `AppsGrid` (`addons/web/static/runtime/chrome.js:7`) MUST read the applications from the shell store, MUST filter by name, short description, summary, or category from a search input, and MUST render one card per application with `data-action="select-app"` and `data-app="<index>"`, marking the active application with `.focus` and `aria-current` (`addons/web/static/runtime/chrome.js:7-66`). Selecting a card MUST call `onSelectApp(app)`.

**JWC-CHROME-003 — menu navigation.** `MenuNav` (`addons/web/static/runtime/chrome.js:68`) MUST hide menus while the Home drawer is active, MUST render at most `MAX_TOP_SECTIONS = 10` top-level sections with the remainder behind a `o_menu_sections_more` toggle (`data-action="toggle-more"`), MUST limit visual indentation to `MAX_MENU_INDENT = 8`, MUST render nested entries in a `role="menu"` popover, and MUST close all dropdowns on outside click (`composedPath`) and on `Escape` (`addons/web/static/runtime/chrome.js:68-243`). Entry markup MUST carry `data-menu`, `data-menu-xmlid`, `data-section`, `data-depth`, `data-hotkey` (top-level indices 1–9 as `(i + 1) % 10`), `aria-haspopup`, `aria-expanded`, and `aria-current`. A section with children MUST use a `data-action="toggle-menu"` button; a leaf MUST use an `open-menu` link. Opening a menu MUST call `onOpenMenu(menu)`.

**JWC-CHROME-004 — tabs.** `TabBar` (`addons/web/static/runtime/chrome.js:244`) MUST render one button per open tab with `data-tab="<index>"`, an active class for the active tab, and a `.close[data-close="<index>"]` control; clicks MUST call `onActivateTab("activate", index)` or `onActivateTab("close", index)`.

**JWC-CHROME-005 — view switcher.** `ViewSwitcher` (`addons/web/static/runtime/chrome.js:279`) MUST derive its choices from `runtime.switchableViewModes(store.get("views"))`, MUST render one `o_view_switcher_button` per mode with `data-action="switch-view"`, `data-view="<mode>"`, `aria-pressed`, an icon, and a label, and MUST call `onSwitchView(mode)` (`addons/web/static/runtime/chrome.js:279-306`). The switcher is appended to `#search-bar` by the composition root (`addons/web/static/app.js`, control-panel wiring).

### 2.5 Navbar, systray and user menu

**JWC-NAVBAR-001 — navbar identity surface.** `NavBar` (`addons/web/static/runtime/navbar.js:72`) MUST render the `web.NavBar` template, MUST expose its class identity on `window.odoo` and `runtime`, and MUST mount its systray and user-menu hosts from the element's `.o_user_menu_items_host` child (`addons/web/static/app.js:222-224`). `MenuDropdown` and `UserMenu` MUST also be exposed with those identities, satisfying the OWCS §8.1 navbar identity surface asserted by `test/js/navbar-spec.test.js:6`.

**JWC-NAVBAR-002 — systray ordering and guard.** `NavBar` MUST consume `sdk.registry.category("systray")` entries, filter them by `isDisplayed` (absent means visible; a function returning falsy excludes; a throwing guard excludes), reverse the ascending sequence order for display, and re-render whenever the category emits `UPDATE` (`addons/web/static/runtime/navbar.js:72-160`). The special key `web.user_menu` MUST route to the user-menu host; other keys render in `o_systray_item[data-systray-key]` slots. `test/js/navbar-spec.test.js:41` verifies this ordering and guard.

**JWC-NAVBAR-003 — user menu entries.** `UserMenu` MUST iterate `sdk.registry.category("user_menuitems")` entries, call factory functions with `(env)`, keep only `{type: "component"}` entries whose `show()` returns truthy, sort by ascending `sequence` (default 100), and emit `user-menu:selected` with the selected action (`addons/web/static/runtime/navbar.js`, `test/js/navbar-spec.test.js:63`). The package MUST register the default `web.profile` entry with `{type: "component", contentComponent: {action: "my-profile", label: "My Profile"}, sequence: 10, show: () => true}` on load.

**JWC-NAVBAR-004 — app and menu drops.** The shell UI MUST hide the navbar brand, breadcrumbs, and menu sections on the Home screen while keeping the systray visible, and MUST open the applications drawer via `setAppDrawer(true)` by toggling `.o_web_client.o_app_drawer_open` and `body.o_home_menu` and `#apps-toggle[aria-expanded]` (`addons/web/static/runtime/shell.js:517-526`). Opening a menu MUST load `{action_model, action_id}` from `/web/action/load` and dispatch the returned descriptor through the action manager (`addons/web/static/runtime/shell.js:575-592`).

### 2.6 Control panel, action container and views

**JWC-LAYOUT-001 — one control panel per workspace.** The composition root MUST mount one `ControlPanel` (`addons/web/static/runtime/control-panel.js:11`) with `onNew`, `onEdit`, `onBreadcrumb`, `onSave`, `onDiscard`, `onExport`, `getSelectedIds`, and page handlers, and MUST append the view switcher to its `#search-bar` host. The control panel MUST render a breadcrumb region, buttons region (`Create` and `Edit` in read mode; `Save` and `Discard` in edit mode), pager region (first/prev/next/last, from–to / total), cog slot, and search slot (`addons/web/static/runtime/control-panel.js:11-151`). Edit MUST stay disabled unless exactly one row is selected; attempting it without a selection MUST notify a warning.

**JWC-LAYOUT-002 — action container ownership.** `ActionContainer` (`addons/web/static/runtime/action-container.js:6`) MUST own each workspace lifecycle: `setAction(action, title)`, `openView(model, modes, domain, options)`, `switchView(viewType)`, `openForm(model, id)` / `editForm()` / `closeForm(rerender)`, `renderActiveView(renderSearch)`, `selectedIds()`, `close()`, and `current()` (`addons/web/static/runtime/action-container.js:6-291`). Every async load MUST capture a gate token and discard stale completions. The container MUST mount the active view into `#content`, set `content.dataset.shellActive = "native"`, and refresh the cog and search view around each render.

**JWC-LAYOUT-003 — view changes are explicit.** `switchView(viewType)` MUST reject non-switchable types and unknown views with a warning, close any inline form, update the store and chrome, and re-render (`addons/web/static/runtime/action-container.js:142-158`). `openForm` MUST close any previous inline form, set `readonly` based on the presence of an id and absence of `forceEdit`, mount the form builder into `#content` as a form-sheet container, and route form title changes back to the control panel (`addons/web/static/runtime/action-container.js:160-195`).

### 2.7 Cog, search view, notifications and secondary UI

**JWC-COG-001 — context cog.** `Cog` (`addons/web/static/runtime/cog.js:24`) MUST read the active context `{model, ids, activeIds, activeId, count, records, store, fields, hasActive, search, dataset, client, env}`, MUST fetch `/web/action/bindings` for `binding_type: "action"` and `"report"` once per model, and MUST render groups with built-in items in the fixed order `print` (`Print PDF`), bound reports, `duplicate`, `export`, `unlink`, `archive`, `unarchive`, followed by `cog_actions` registry additions and bound actions (`addons/web/static/runtime/cog.js:24-255`). Visible items MUST obey their select-then-act predicates: `duplicate` requires exactly one selected record; `export`, `unlink`, `archive`/`unarchive` require a selection, and archive state must match `active` / `selectionActive`. Execution MUST call `dataset.callKw(model, method, [ids], ...)` and notify plus refresh on completion.

**JWC-SEARCH-001 — search view surfaces.** `SearchView` (`addons/web/static/runtime/search-view.js:7`) MUST render a text input, active facets with removable controls, `filters`, `group-by`/`group-by2`, `favorites`, aggregate selector, page-size selector, and a Clear control when any criterion is active. Filter menus MUST insert a divider when an arch `<separator/>` changes, favorites MUST distinguish arch favorites (no remove control) from user favorites (with `favorite-remove`), and saving an empty favorite name MUST notify `"Favorite name is required"` (`addons/web/static/runtime/search-view.js:7-178`).

**JWC-SHELL-006 — notifications, palette, drawer, theme.** `NotificationCenter` MUST deduplicate consecutive equal message+level entries by incrementing `count`, cap its history at its limit, and expose `push`, `entries`, `unreadCount`, `markAllAsRead`, `clearAll` (`addons/web/static/runtime/shell.js:265-305`). `CommandPalette` MUST register commands and execute them without `eval` (`addons/web/static/runtime/shell.js:328-435`). `Drawer` MUST open with a title and trusted HTML, and `Theme` MUST persist light/dark selection in `localStorage` (`addons/web/static/runtime/shell.js`). The `ShellUi` MUST register shell commands for apps, theme, notifications, profile, each application, and top-level actionable menus (`addons/web/static/runtime/shell.js:681-701`).

**JWC-SHELL-007 — hash state and tabs.** The composition root MUST serialize view state into the URL fragment (`action`, `model`, `menu_id`, `view`, `text`, `filters`, `groupby`, `groupby2`, `order`, `limit`, `offset`, `aggregate`) via `encodeHash`, update it with `history.replaceState`, and rebuild state from the fragment on `hashchange` (`addons/web/static/app.js:509-529,687-711`). Tabs MUST be tracked in shell state and follow `closeTab(index)` / `openTab(title, renderer, icon)` semantics; closing the final tab MUST close the action workspace and return to Home (`addons/web/static/app.js:472-507`). `mountClientAction` MUST honour `target` `current`, `new` (modal dialog inside `#modal`), `fullscreen` (`body.o_client_fullscreen`), and `main` (reset tabs) (`addons/web/static/app.js:537-570`).

### 2.8 Hydration, islands, assets and realtime

**JWC-HYDRATE-001 — SSR payload.** `SsrRenderer.render` (`src/jodoo/core/web/SsrRenderer.java:49`) MUST inject the initial navigation, session and generation into the shell and embed one `application/json` script with id `jodoo-hydration` (`src/jodoo/core/web/SsrRenderer.java:43-47`). The page MUST contain no server-side hydration of nodes: the client reads the payload, displays the identity/generation status, and enhances static regions through plain DOM bindings (`addons/web/static/runtime/shell.js:703-800`, `bindHydratedDom`).

**JWC-HYDRATE-002 — islands.** The client MUST mount only `[data-island][data-template]` nodes whose template is registered, by clearing the placeholder and calling `runtime.mountIsland(node, templateName, state)` (`addons/web/static/app.js:670-686`). `mountIsland` MUST render the registered `<t t-name>` template by escaping `t-esc` bindings and drive it from a `Reactive.effect` when available; it MUST set `data-island-mounted="1"` and remove it on dispose (`addons/web/static/runtime/index.js:77`).

**JWC-HYDRATE-003 — asset allowlist.** Client asset URLs MUST pass the allowlists: `safeAssetPath` (`/web/addons/<addon>/<path>.(css|js|xml)`, no `..` or `//`), `safeQwebPath` (`/web/webclient/qweb/<16 hex>`), and `safeCompiledPath` (`/web/assets/<bundle>/<16 hex>/compiled.(css|js)?checksum=<hex>`) (`addons/web/static/runtime/index.js:21-39`). Anything else MUST be dropped. The realtime bus MUST only start against the local bus port exposed by the session and MUST re-render on record/reload notifications (`addons/web/static/app.js:344-360`).

---

## 3. Menu System

### 3.1 Backend model and payload

`ir.ui.menu` (`IrDefs`, `src/jodoo/core/ir/IrDefs.java`) declares `name`, `active`, `sequence` (default 10), `parent_id`, `child_id`, `complete_name`, `web_icon`, `web_icon_data`, and `action` (reference), with `load_menus`. `MenuService.loadMenus(env)` (`src/jodoo/core/ir/MenuService.java:52`) MUST keep only active menus, MUST filter by `groups_id` unless the caller is the superuser (union of the user's groups and their implied groups), MUST sort siblings by `(sequence, id)`, MUST exclude menus whose ancestor is inactive (orphans), and MUST build a single payload with a synthetic `"root"` entry and one entry per reachable menu (`src/jodoo/core/ir/MenuService.java:52-108`).

**JWC-MENU-001 — menu payload shape.** `load_menus` MUST return `{root: "root", menus: {"root": {id: "root", name: "root", parent_id: null, app_id: null, action_model: null, action_id: null, xmlid: null, web_icon: null, web_icon_data: null, children: [...]}, "<id>": {id, name, parent_id, app_id, action_model, action_id, xmlid, web_icon, web_icon_data, children}}}` (`src/jodoo/core/ir/MenuService.java:90-107`). `root.children` MUST list top-level applications; `app_id` MUST be assigned recursively to every descendant; `action_model`/`action_id` MUST be split from the menu's `action` reference; `action_id` is `null` when absent. This is jodoo's object-keyed envelope; OWCS §13.3 uses the `web_menus` key with integer-keyed records and `appID`, `actionID`, `actionPath`, `backgroundImage`, `webIconDataMimetype` (implementation difference: jodoo's client normalizes both shapes and derives app actions on the client).

**JWC-MENU-002 — application descriptors.** `/web/apps` MUST return `{uid, generation, apps: [...]}` where each app is derived from a `root.children` menu as `{id, menuId, name, xmlid, actionModel, actionId, webIcon, webIconData}` (`src/jodoo/core/web/WebApp.java:469-494`). A root menu is an application even if its addon is not flagged `application`. `/web/bootstrap` MUST add `menus`, `assets` (addon asset descriptors), `qweb`, `compiled` (bundle URLs), and `esm` (`{bridge, bundles}`) to that payload (`src/jodoo/core/web/WebApp.java:496-518`).

**JWC-MENU-003 — menu action resolution.** `MenuService.action(env, menuId)` MUST resolve a menu's action reference to `{action_model, action_id}`; selecting an application MUST pick its actionable item — the app's own `action_id` if present, otherwise the first actionable descendant — and switch the active application (`addons/web/static/runtime/shell.js:558-592`; `MenuTree.firstActionableItem`, `addons/web/static/runtime/menu.js:80-110`).

### 3.2 Client menu tree and rendering

**JWC-MENU-004 — menu tree normalisation.** `MenuTree` (`addons/web/static/runtime/menu.js:6`) MUST accept either the Odoo envelope `{root, menus}` or a flat map, MUST derive top-level applications from `root.children`, MUST collect actionable descendants into subsections (deduplicating by `action_id` across subsections with a shared `seen` set), MUST drop a subsection that has neither items nor a section action, and MUST resolve each application's action as its own action, the first actionable subsection's action, or the first actionable item (`addons/web/static/runtime/menu.js:6-110`).

**JWC-MENU-005 — menu rendering surface.** `MenuNav` MUST render menu entries with the attributes listed in JWC-CHROME-003, MUST show a dropdown for nested entries, MUST close open dropdowns when the user clicks outside (using `event.composedPath()`), presses `Escape`, or activates an entry, and MUST switch hovered entries only while a dropdown is already open (`addons/web/static/runtime/chrome.js:68-243`).

**JWC-MENU-006 — Home and app switcher behaviour.** Home MUST render the application drawer open, hide navbar menus, and allow selecting an app; selecting an app MUST close the drawer and hide `#apps`, set the navbar brand title, and open the app's first actionable menu action when present (`addons/web/static/runtime/shell.js:558-573`). `toggleApps()` MUST choose `showApps()` or `closeApps()` based on whether the drawer is currently open (`addons/web/static/runtime/shell.js:552-556`).

---

## 4. Action System

### 4.1 Backend action models

The six built-in action models in `IrDefs.ACTION_MODELS` are `ir.actions.act_window`, `ir.actions.act_window_close`, `ir.actions.act_url`, `ir.actions.client`, `ir.actions.server`, `ir.actions.report` (`src/jodoo/core/ir/IrDefs.java:42`). `TARGETS` are `current`, `new`, `fullscreen`, `main` (`src/jodoo/core/ir/IrDefs.java:41`). `act_window` declares `res_model` (required), `view_mode` (default `"list,form"`), `mobile_view_mode` (default `kanban`), `view_id`, `search_view_id`, `domain`, `context` (default `"{}"`), `res_id`, `target`, `view_ids`, `limit` (default 80), `usage`, `filter`, `cache` (default true); `act_window_view` declares `sequence`, `view_id`, `view_mode`, `act_window_id`, `multi`; `act_url` declares `url` and `target` (`new`/`self`/`download`); `client` declares `tag` (required), `target`, `res_model`, `context`, `params`; `server` declares sequence, usage, state, code, model, method, value, language, code block; `report` declares `report_name`, `report_type` (`qweb-pdf`/`qweb-html`/`qweb-text`/...), binding fields, `print_report_name`, `attachment`, `attachment_use`, `multi` (`src/jodoo/core/ir/IrDefs.java`).

**JWC-ACTION-001 — descriptor shape.** `ActionService.descriptor(env, actionModel, actionId)` MUST reject an unknown action model and MUST return common fields `id`, `type`, `name`, optional `binding_model_id`, `binding_type`, `xmlid`, `target`, `context`, `domain`, `help`, `path`, `usage`, `icon`, plus the model-specific fields listed above (`src/jodoo/core/ir/ActionService.java:66-100`). `views` MUST be a list of `[view_id|null, view_mode]` pairs: `act_window_view` rows sorted by `(sequence, id)` first, then the preferred `view_id` promoted to the front with its type, then any `view_mode` types not yet covered appended as `[null, mode]` (`src/jodoo/core/ir/ActionService.java:32-64`).

**JWC-ACTION-002 — client action validation.** A client action tag MUST match `[A-Za-z0-9_.:/-]+`, be at most 128 characters, `context` at most 4096 characters, and `params` at most 16384 characters and parse as a JSON object; `act_window` and `act_window_view` validations MUST reject invalid model/view references (`src/jodoo/core/ir/ActionService.java:22-26,` validation helpers). `bindings(env, resModel, bindingType)` MUST return the model's bound actions ordered by name (`src/jodoo/core/ir/ActionService.java:108`).

### 4.2 Action loading and dispatch

**JWC-ACTION-003 — action load contract.** `GET /web/action/load` MUST accept `xmlid`, or `action_id` as a numeric id, `model,id` reference, dotted xmlid, or action `path`, with optional `action_model`; it MUST return the descriptor plus `executable: true`, and `close: true` for `ir.actions.act_window_close`; unknown or missing references MUST return 400 (`src/jodoo/core/web/WebClientProtocol.java:296-355`). The client lookup `/web/action/bindings?model=&binding_type=` MUST return `{actions: [...]}` (`src/jodoo/core/web/WebClientProtocol.java:286`).

**JWC-ACTION-004 — last request wins.** Multiple in-flight `doAction` calls MUST apply last-request-wins: each call increments a sequence id, and only the latest request id may open an action, dispatch an executor side effect, or recurse on a returned action (`addons/web/static/sdk/action.js:148-181,183-198`; OWCS `WCR-ACTION-001`). A stale request MUST resolve to `undefined` and MUST NOT mutate the stack.

**JWC-ACTION-005 — unknown types rejected.** `doAction` MUST throw for a missing or non-string `type`, for a `type` that is neither one of the six built-in executors nor present in `actionHandlers` (`sdk.registry.category("actionHandlers")`) or the manager's own handlers, and MUST NOT silently ignore an unknown action (`addons/web/static/sdk/action.js:151-170`; OWCS `WCR-ACTION-002`).

**JWC-ACTION-006 — built-in coverage.** `doAction` MUST dispatch each of the six built-in types to its executor: `act_url`, `act_window`, `act_window_close`, `client`, `server`, `report` (`addons/web/static/sdk/action.js:83-92`; OWCS `WCR-ACTION-003`).

**JWC-ACTION-007 — uncommitted-changes guard.** Before opening an `ir.actions.act_window` action with `target !== "new"`, no `options.newWindow`, and no `options.forceLeave`, the manager MUST await the configured `beforeLeave` check, MUST re-check request freshness after awaiting, and MUST abort (emit `action:blocked` with reason `uncommitted_changes`, return `null`) if the check returns `false` (`addons/web/static/sdk/action.js:183-198`; OWCS `WCR-ACTION-004`). The application MUST install the check to refuse navigation when an active form or view record reports `isDirty` (`addons/web/static/app.js`, `setUncommittedChangesCheck`).

**JWC-ACTION-008 — client action via registry.** A client action MUST resolve its `tag` through `sdk.registry.category("actions")`, MUST throw `unknown client action tag: <tag>` when absent, MUST parse `context`/`params` as dictionaries (dropping prototype keys), and MUST open with `{kind: "client", tag, component, params}` (`addons/web/static/sdk/action.js:206-224`; OWCS `WCR-ACTION-005`). `registerActionHandler(type, handler)` MUST reject built-in types, keys starting `__`, and non-functions, and MUST store the handler both locally and in the `actionHandlers` registry (`addons/web/static/sdk/action.js:97-104`).

**JWC-ACTION-009 — server and report normalisation.** `ir.actions.server` MUST call `/web/action/run` (or a host-run `runAction`) with `{action_id, action_model, active_model, context, uid}`; a falsy result MUST normalise to `{type: "ir.actions.act_window_close"}` and a returned descriptor MUST be re-dispatched through `doAction` (`addons/web/static/sdk/action.js:225-236`; OWCS §13.2 `action_run_result`). `ir.actions.report` MUST POST the payload from `reportRequest` to `/web/action/report` (fields `report_name, report_type, format, action_id, xmlid, active_ids, active_id, context, data`), adopt the action, and call the report handler with the response when it has a `url` (`addons/web/static/sdk/action.js:115-137,237-250`).

**JWC-ACTION-010 — context forwarding.** `forwardActionContext(context, {isEmbeddedAction})` MUST drop keys matching `/^(default_|search_default_|show_|.*_view_ref$|group_by$|active_ids?$|orderedBy$)/` and, unless `isEmbeddedAction`, MUST also drop `current_embedded_action_id`, `parent_action_embedded_actions`, `parent_action_id`, and `from_embedded_action` (`addons/web/static/sdk/action.js:43-59`; OWCS §13.2 `action_context_keys`). A client dictionary parser MUST accept JSON strings and objects and cap size at 16384 characters.

**JWC-ACTION-011 — stack and breadcrumbs.** `open(action, options, requestId, context)` MUST only accept the current request id, push the action, emit `action:opened` with `{action, index}`, and invoke the installed dispatcher with `(action, index, context)`; `close()` MUST pop and emit `action:closed` (`addons/web/static/sdk/action.js:173-182`). `currentAction` and `breadcrumbs` MUST reflect the stack (`addons/web/static/sdk/action.js:93-94`).

### 4.3 Client dispatch into the shell

**JWC-ACTION-012 — shell dispatcher.** The application MUST install an `ActionManager` dispatcher that handles each returned descriptor: `ir.actions.act_window` sets activity state and opens a tab through `ui.openView(res_model, view_mode, domain, {resId})`; `ir.actions.act_url` notifies and does not navigate by itself; `ir.actions.client` resolves the component from the context, the `actions` registry, `window.jodooComponents`, or `runtime.resolveClientActionSurface(tag)`, mounts it via `mountClientAction`, or renders a fallback for an unimplemented tag; `ir.actions.server` notifies; `ir.actions.report` notifies unless the report handler already produced a document; any other type renders the fallback surface for its type (`addons/web/static/app.js:579-613`). `window.jodooComponents.register(tag, component)` MUST validate `tag` and `component.mount` and register the component in the `actions` category (`addons/web/static/app.js`, bridge registration).

**JWC-ACTION-013 — breadcrumbs endpoint.** `POST /web/action/load_breadcrumbs` MUST accept `{uid, actions: [{action} | {model, resId}]}` and return one entry per input: `{display_name}` or `{error}`. Consecutive identical client actions MUST error with `Client actions don't have multi-record views`; a server action without `path` MUST error; `resId == "new"` MUST produce `"New"`; otherwise the record name is resolved by `name_get`, with model read permission checked for `act_window` targets (`src/jodoo/core/web/WebClientProtocol.java:367-492`).

**JWC-ACTION-014 — report endpoint.** `POST /web/action/report` MUST accept `action_id` or `xmlid`, an optional `report_type`/`format`, `active_ids`/`active_id`, `context`, and `data`, and MUST produce a same-origin `/report/<type>/<name>` URL (or a controlled error); the client MUST validate the returned URL against `/report/(pdf|html|text)/`, further restrict `actionReport` to a whitelist of report types, and open it without external navigation (`src/jodoo/core/web/WebClientProtocol.java:493-564`; `addons/web/static/app.js` `openReportResult`). This realises OWCS §13.2 `action_run_result`/report acceptance within jodoo's same-origin CSP.

**JWC-ACTION-015 — target semantics.** `mountClientAction` MUST treat `target: "new"` as a modal dialog inside `#modal` with a close control, `"fullscreen"` as a body-level fullscreen client action, `"main"` as a tab-resetting action, and any other target as a normal tab over `#content` (`addons/web/static/app.js:537-570`).

---

## 5. View System

### 5.1 View types and descriptions

**JWC-VIEW-001 — view type set.** `IrDefs.VIEW_TYPES` is `["list", "tree", "form", "graph", "pivot", "calendar", "kanban", "search", "qweb", "map"]` (`src/jodoo/core/ir/IrDefs.java:39-40`). The client runtime registers built-in view descriptions for `search`, `list`, `form`, `kanban`, `graph`, `pivot`, `calendar`, `dashboard`, and `map` at ascending sequences (`addons/web/static/runtime/search-view.js:177`, `list-view.js:239`, `chart-view.js:161`, `map-view.js:157`, wrapped by `addons/web/static/runtime/view.js:449-452`); `runtime.viewRegistry` resolves custom types registered by addons. `tree` is an alias for the `list` surface (`viewSurfaceId`, `addons/web/static/runtime/shell.js:82-86`).

**JWC-VIEW-002 — switchable views.** `NON_SWITCHABLE_VIEW_TYPES` MUST contain `search`; `isSwitchableView(type)` MUST exclude unknown/empty types and `search`; `switchableViewModes(views)` MUST return the keys of the available `views` that pass the check (`addons/web/static/runtime/shell.js:74-79`). Attempting to switch to an excluded type MUST notify a warning and leave the active view unchanged (`addons/web/static/runtime/action-container.js:142-158`).

**JWC-VIEW-003 — view data contract.** `/web/dataset/load_views` MUST accept `model`, `views` (comma-separated, default `list,form,search`), and `context`, and MUST return `{views: {<type>: descriptor}, models: {<model>: {fields}}, fields, generation, filters, groupby, chatter}` (`src/jodoo/core/web/WebClientProtocol.java:807-848`). Each descriptor MUST be `ViewService.getView(root, model, type, null)` and MUST carry `models: {<model>: [visible field names]}` (jodoo extension over OWCS §13.1; retained for addons that inspect related models). `fields` and `models[model].fields` MUST be filtered by the caller's visible field groups (`visibleFields`/`filterFields`, `src/jodoo/core/web/WebClientProtocol.java:820-845`). `chatter` MUST be true when the model uses the `mail.thread` mixin. `GET /web/view` MUST validate the model and `view_type` against `IrDefs.VIEW_TYPES` and return `{uid, generation, view: descriptor, fields: visible fields}`, enforcing model read ACL for non-superusers (`src/jodoo/core/web/WebApp.java:520-556`).

**JWC-VIEW-004 — descriptor fields.** `ViewService.getView` MUST return `id, name, type, model, priority, mode, arch_fs, postprocess, arch_prev, arch, ir, xmlid` (`src/jodoo/core/ir/ViewService.java:119-151`). `arch` MUST be the combined, translated, group-postprocessed arch; `ir` MUST be the compiled semantic IR from `ViewIrCompiler.compile(arch)` (`src/jodoo/core/ir/ViewIrCompiler.java:32-46`); `arch_prev` is the pre-translation/pre-postprocess arch and `arch_fs` the file-system arch (`archOf`, `src/jodoo/core/ir/ViewService.java:152`).

### 5.2 View stack identity and lifecycle

**JWC-VIEW-005 — four prop validations.** `View.setup(props, env)` MUST throw when `resModel` is missing/not a non-empty string, when `type` is missing/not a non-empty string, when exactly one of `arch` and `fields` is supplied, or when exactly one of `searchViewArch` and `searchViewFields` is supplied (`addons/web/static/runtime/view.js:292-303`; OWCS `WCR-VIEW-001`, asserted by `test/js/view-spec.test.js:15`).

**JWC-VIEW-006 — initial load in `willStart`.** The initial view load MUST happen in `willStart()` through `loadView(props)`, which MUST resolve the descriptor, build controller props, construct the `Controller` and the fixed `WithSearch`, register the controller in `WithSearch` under slot `"controller"`, and increment `loadCount` (`addons/web/static/runtime/view.js:306-325`; OWCS `WCR-VIEW-002`). `loadView` MUST throw `unknown view type: <type>` when no descriptor with a function `Controller` resolves.

**JWC-VIEW-007 — reload only on structural props.** `updateProps(nextProps)` MUST call `setup` and re-run `willStart` only when `arch`, `type`, or `resModel` changed, and MUST only update stored props (and the `WithSearch` props) for any other prop change such as search keys (`addons/web/static/runtime/view.js:327-337`; OWCS `WCR-VIEW-003`, `test/js/view-spec.test.js:33`).

**JWC-VIEW-008 — descriptor `props` hook and `Controller`.** If `descr.props` is a function, the view MUST invoke `descr.props(viewPropsCopy, descr, env)` to produce the final controller props; otherwise it MUST copy the view props. The controller class MUST come from `descr.Controller`, never from a fixed import, and the search layer MUST be composed through the fixed `WithSearch` component (`addons/web/static/runtime/view.js:309-325`; OWCS `WCR-VIEW-004/005`, `test/js/view-spec.test.js:69`).

**JWC-VIEW-009 — preserved stack identity.** `View`, `WithSearch`, `Controller`, `Renderer`, `ArchParser`, the view description registry and `descr.props()` addressing MUST keep their exported identities and names across built-in and addon view descriptions (`addons/web/static/runtime/view.js:8-198,` tail exports; OWCS `WCR-VIEW-006`). Presentation inside a view may change; the addressing chain must not.

**JWC-VIEW-010 — description registration and resolution.** `registerViewDescription(key, description, options)` MUST require a function `Controller`, default `type` to `key`, default `props` to the arch-compiling `defaultViewProps`, and register the description under both `key` (when different from `type`) and `type` in `sdk.registry.category("views")` and `runtime.viewRegistry` (`addons/web/static/runtime/view.js:228-244`). `resolveViewDescription` MUST prefer the `js_class` value (from props or `arch`'s root `js_class` attribute), then the requested `type`, and MUST synthesize a registration when `runtime.viewRegistry` has a component for that type (`addons/web/static/runtime/view.js:246-257`). `normalizeViewDescription` MUST map payload aliases `toolbar` → `actionMenus` and `filters` → `irFilters`, and hoist `raw.filters` into `views.search.irFilters` when absent (`addons/web/static/runtime/view.js:258-282`).

**JWC-VIEW-011 — ViewBuilder mounting.** `ViewBuilder.mount(type, context, container)` MUST destroy the previous instance, allocate a new `"view"` gate token, and when `context` has neither `model` nor `resModel` follow the legacy `build` + `mount` path; otherwise it MUST construct the canonical `View` with `{resModel, type, viewType, arch, fields, searchViewArch, searchViewFields, js_class, env, builder, gate}`, call `view.willStart()`, assign `view.renderToken = token`, call `view.mount(container)`, and store `currentView`/`currentOWCSView` (`addons/web/static/runtime/view.js:354-445`). `build` MUST reuse or create a `ViewStore` as the store prop and expose `props.state = store.data` (`addons/web/static/runtime/view.js:381-399`). `destroy()` MUST unmount whichever of the two paths is current. `runtime.createViewBuilder(env, gate)` MUST return this builder (`addons/web/static/runtime/index.js:104`).

**JWC-VIEW-012 — async refresh tokenisation.** A view refresh from `searchRead` MUST capture a gate token; the `Controller.refreshRecords(token)` path MUST compare the token with both `gate.isCurrent("view", token)` and the controller's render token before writing `records`/`total` to the store, and MUST load display names for many2one fields (`addons/web/static/runtime/view.js:8-177`). Group loads, form loads, onchange results, and action loads MUST apply the same stale-token discard rule.

### 5.3 Built-in view semantics

**JWC-VIEW-013 — search view.** The `search` view MUST compile the search arch via `ArchCompiler.searchSpec`, feed `SearchManager.setSearchIR`, and render filters, group-bys, favorites, aggregate, and page size as described in JWC-SEARCH-001. `SearchManager` (`addons/web/static/sdk/search.js:53`) MUST persist user favorites under `jodoo_favorites:<uid>:<model|*>` in `localStorage`, MUST expose `serialize()`/`restore(state)` using `{text, filters, groupby, groupby2, order, limit, offset, aggregate}`, MUST validate orders against `SAFE_ORDER`, limit `1..200`, non-negative offset, and safe aggregate names, and MUST emit `search:changed` on every criterion change (`addons/web/static/sdk/search.js:73-316`).

**JWC-VIEW-014 — list view.** `ListView` (`addons/web/static/runtime/list-view.js:7`) MUST render `viewType` `list` with the first eight visible fields (or all `ArchCompiler.fields(ir)` names when present) as sortable `th[data-action="sort"]` headers and `tr.o_data_row[data-action="edit"][data-id]` rows with a selection checkbox, formatted values, and `visibleButtons("list", record)` object/URL buttons; an empty list MUST render `EmptyState.html("No records", "Adjust search filters or create a new record.")` (`addons/web/static/runtime/list-view.js:7-240`). Row selection MUST update `.selected` classes and the select-all checked/indeterminate state, emit `"selection-change"` with `{ids}`, and gate toolbar object buttons, Delete Selected, and Export CSV. Grouped lists MUST render `tr.group-row.o_group_row[data-action="expand"][data-key]` with aggregate columns and asynchronously fill expanded `tr.group-items[data-key][data-domain]` with child rows (`addons/web/static/runtime/list-view.js`). Export MUST produce an RFC-4180 CSV with UTF-8 BOM, `\r\n` newlines, `<model>.csv`, and emit `"download"`.

**JWC-VIEW-015 — form view.** `FormView` (`addons/web/static/runtime/form-view.js:9`) MUST load an existing record with `searchRead(model, [["id","=",id]], fields, "", 1, 0)` or build defaults for a new record, MUST create a `RecordProxy` and a `FieldBinder`, MUST render the compiled form layout (`ArchCompiler.layout(ir, "form")`) with `group` sections, statusbar pills, attachments, and chatter when available, and MUST provide `save`, `discard`, delete for existing records, and `setReadonly(flag)` (`addons/web/static/runtime/form-view.js:9-550`). Inline form rendering MUST use `autoRender = false` and re-render via `afterRender` item rebinding so focus is preserved; dialog rendering MUST include a `.o_dialog_header` with close control and `.o_form_actions`. `Ctrl/Cmd+S` MUST trigger save and `Escape` close (dialog mode bound to the modal parent). Required-field validation and onchange diff application MUST complete before save.

**JWC-VIEW-016 — kanban view.** `KanbanView` (`addons/web/static/runtime/kanban-view.js:8`) MUST group records by the arch's `default_group_by` when that field exists, otherwise by `search.groupby` or the first candidate `selection`/`many2one`/`boolean` field, or `"id"`. A `selection` field with declared options MUST render columns in declaration order (including empty columns); other fields MUST bucket by formatted value and append a `"None"` label for falsy values (`addons/web/static/runtime/kanban-view.js:8-119`). Each card MUST carry `data-action="open"`, `data-id`, display name, non-id/name field meta lines, decoration classes (color 1–11 as `o_kanban_color_<n>`, priority stars capped at 5), and `visibleButtons("kanban", record)`. `cardDecoration(record, rec)` is the documented extension hook and MUST default to `""`.

**JWC-VIEW-017 — chart views.** `GraphView`, `PivotView`, `CalendarView`, and `DashboardView` (`addons/web/static/runtime/chart-view.js:13,54,81,134`) MUST group with the shared rule `[search.groupby || primary fallback]` plus `search.groupby2`, load through `dataset.readGroup(model, groups, activeDomain(), aggregateSpec())`, and render graph bars, pivot table (group columns plus aggregate column), calendar month grid with previous/next month navigation, and dashboard cards respectively. A calendar view without a date/datetime field MUST notify `"No date field for calendar view"`. `aggregateSpec()` MUST parse `"avg:field"`-style selections into ordered `field:op` entries.

**JWC-VIEW-018 — map view.** `MapView` (`addons/web/static/runtime/map-view.js:73`) MUST read arch attributes `geo_field`, `lat`, `lng`, `name_field`, `tile_source`, `default_lat`, `default_lng`, `default_zoom`, MUST accept only allowlisted `TILE_SOURCES`, MUST parse WKT point/multipoint/linestring/polygon geometry, and MUST render SVG with a 640×360 viewBox; with no external tiles it MUST show `"Offline map grid (no external tiles)"`. The `geometry` field widget MUST be read-only and render via `runtime.widgetRegistry`.

**JWC-VIEW-019 — widgets and formatters.** Field rendering MUST go through `runtime.widgets.html(name, meta, value, readonly, required, placeholder, options)` with widgets registered in `widgetRegistry`; reading uses `read(el, meta)`, writing uses `write(el, value, meta)` (`addons/web/static/runtime/widgets.js:1-422`). All text values MUST be escaped; URLs MUST be limited to `http(s)://` or same-origin `/` paths (no `//`), images to same-origin `/web/(content|image)/...`, and selection values MUST support `[code, label]` pairs or flat lists. Display formatting MUST resolve through `runtime.formatterRegistry` keyed by field type; the canonical keys are `binary, boolean, char, date, datetime, float, float_factor, float_time, html, integer, json, many2one, many2one_reference, one2many, many2many, monetary, percentage, properties, properties_definition, reference, selection, text` (`addons/web/static/runtime/widgets.js`, OWCS §13.1 `field_format_registry`, `test/js/view-spec.test.js:139`).

### 5.4 View switching and action-driven opening

**JWC-VIEW-020 — view selection order.** `ActionContainer.openView(model, modes, domain, options)` MUST request `modes` from `dataset.loadViews`, compile each descriptor's `arch`/`ir` into `store.ir[mode]`, set `fields`, configure `SearchManager`, and derive the initial view type: an explicit `options.hash.view` when switchable wins, otherwise an `options.resId` forces `"form"`, otherwise the first requested mode that is a switchable loaded view, otherwise the first loaded switchable view (`addons/web/static/runtime/action-container.js:78-140`). An action's first `view_mode` entry therefore wins over any hard-coded view order, while an explicit hash view or requested record still wins.

**JWC-VIEW-021 — records required for multi-record views.** The `openView` path MUST reset the view store to empty and show a skeleton while loading; a missing surface MUST render the fallback notice via `props.fallback(viewSurfaceId(type), "unimplemented-view-type")` and leave the search and cog rendered (`addons/web/static/runtime/action-container.js:78-140,226-250`).

---

## 6. View Arch Semantics

### 6.1 Arch sources, inheritance and combined arch

**JWC-ARCH-001 — arch precedence.** The arch body of a view MUST resolve as `arch_db` (translated database arch) first, then the static `arch` field, then `arch_fs`; `combinedArch` and `archOf` enforce this precedence (`src/jodoo/core/ir/ViewService.java:66-108,152-160`). `ir.ui.view` declares `name`, `model`, `key`, `priority` (default 16), `type` (selection over the view types), `arch`, `arch_db`, `arch_fs`, `arch_prev`, `postprocess` (default true), `inherit_id`, `inherit_children_ids`, `mode` (`primary`/`extension`, default `extension`), `active` (default true), with `get_view`/`combined_arch` methods (`src/jodoo/core/ir/IrDefs.java`). Parsing MUST disable DOCTYPE and external entities (`ViewService.parseArch`).

**JWC-ARCH-002 — default primary view.** `defaultView(env, model, viewType)` MUST choose the active primary view for `(model, type)` with the lowest `priority`, tie-broken by `name`, ignoring the default priority when none is set; it MUST return `0` when none exists (`src/jodoo/core/ir/ViewService.java:46-64`). A requested `viewId` that does not resolve MUST throw `no default view for <model>.<type>`.

**JWC-ARCH-003 — inheritance application order.** `combinedArch(env, viewId)` MUST collect all active `extension` views transitively inheriting from the root, order them by inheritance depth (root-level specs first), then `priority`, then `name`, then `id`, and apply their specs to the root arch in that order; when the requested view is itself a non-root `primary` view, it MUST first resolve the closest primary parent and then apply its own specs (`src/jodoo/core/ir/ViewService.java:66-105`).

**JWC-ARCH-004 — xpath specification positions.** A spec MUST locate its target by `expr` or `name` (`xpath` expression, default `.//*[@name='...']`) and MUST apply one of five positions: `inside` (default, append children), `replace`, `before`, `after`, or `attributes` (each child `<attribute name="..." value="..."/>` sets or removes an attribute) (`src/jodoo/core/ir/ViewService.java:365-460`; OWCS §6 view inheritance surface). `validateArch` MUST reject `xpath`/`position` in a non-extension arch and an extension arch without any xpath or position spec (`src/jodoo/core/ir/ViewService.java:262-288`).

**JWC-ARCH-005 — postprocessing and translation.** `postprocessArch` MUST remove elements whose `groups` attribute denies access to the acting user (checking group xmlids, skipping for the superuser, and passing through when no `res.groups` model exists) (`src/jodoo/core/ir/ViewService.java:237-260`). `translateArch` MUST translate the user-visible attributes `string`, `help`, `placeholder`, `title`, `confirm`, `sum`, `avg`, and `tooltip` according to the active language catalog (`src/jodoo/core/ir/ViewService.java:217-235`).

### 6.2 Semantic IR and client arch compiler

**JWC-ARCH-006 — compiled IR shape.** `ViewIrCompiler.compile(arch)` MUST compile the combined arch into a tree of `<node {tag, attrs, children}>` maps plus `{type: "text", text}` text nodes, omit empty `children`, cache at most 1024 entries, and return `null` for an empty arch (`src/jodoo/core/ir/ViewIrCompiler.java:32-78`). The client MUST prefer `descriptor.ir` when provided and otherwise compile `descriptor.arch` with the injected parser (`ArchCompiler.compile(xml, ir)`, `addons/web/static/sdk/arch.js:83-104`; cache limit 512).

**JWC-ARCH-007 — modifiers.** On IR hydration, `ArchCompiler` MUST compile the modifier attributes `invisible`, `readonly`, `required`, `states`, and `attrs` into `node.modifiers` via `Modifier.compile(spec)`; `t-foreach` MUST become `{type: "foreach", expr, as, ifExpr}` and `t-if` MUST become `{type: "if", expr}` (`addons/web/static/sdk/arch.js:16-82`; `Modifier.compile`, `addons/web/static/sdk/modifiers.js:61-81`). `Modifier.compile` MUST accept booleans, `1/0`, `"true"/"false"`, or expression ASTs for the scalar modifiers; `states="a,b"` MUST compile to `["state", "not in", ["a","b"]]` combined with any existing invisible modifier; `attrs` MUST apply either direct `{invisible, readonly, required}` booleans/domains or an expression evaluated through the SDK expression engine (`addons/web/static/sdk/modifiers.js:61-100`). `Modifier.evaluate(compiled, record, env)` MUST return `{invisible, readonly, required}` booleans, with `env = {uid, active_id, model}` (`addons/web/static/sdk/modifiers.js:82-115`). Modifiers MUST never use `eval`/`new Function`.

**JWC-ARCH-008 — buttons.** `ArchCompiler.buttons(ir, viewType)` MUST only consider a root arch whose tag equals `viewType` and MUST walk all `<button>` nodes; `type` defaults to `"object"`. Object buttons MUST require a `name` matching `/^[a-z][a-z0-9_]*$/`; action buttons (`type="action"`) MUST require a non-empty `name` and expose `action: name`; URL buttons (`type="url"`) MUST accept only `http(s)://` or `/` URLs that do not start with `//`, with `target` `_self` only when explicitly set to `_self` and `_blank` otherwise (`addons/web/static/sdk/arch.js:106-132`). Every button result MUST carry `type`, `name`, `string`, `cls`, `icon`, `modifiers`, and `confirm` where applicable. The client MUST invoke object buttons with the selected ids and `context` (`dataset.callKw(model, name, [ids], {context})`), open action buttons through the action loader, and open URL buttons only after re-applying the URL safety rule (`addons/web/static/runtime/view.js:8-177`).

**JWC-ARCH-009 — fields and object list.** `ArchCompiler.fields(ir)` MUST return the `name` of every `<field>` node in document order (`addons/web/static/sdk/arch.js:133-137`).

**JWC-ARCH-010 — search arch.** `ArchCompiler.searchSpec(ir)` MUST require a root `search` tag and produce `{filters, groupbys, fields, favorites}`: `<filter>` entries carry `{name, string, domain, context, separator, defaultFilter}` where `defaultFilter` is true for `default="1"` or `"true"` and `separator` becomes `"/"` after a `<separator/>` until consumed; `<groupby>` entries carry `{name, string, domain, context}`; `<field>` entries carry `{name, string, filterDomain}` from `filter_domain`; `<filter>` elements inside `<favorites>` go to `favorites` (`addons/web/static/sdk/arch.js:138-175`).

**JWC-ARCH-011 — layout and groups.** `ArchCompiler.layout(ir, viewType)` MUST require a root matching `viewType` and return `{groups, fields}`: each field spec is `{name, string, widget, placeholder, modifiers, readonly, required, invisible, domain, context, onChange}` (parsed from `readonly`, `required`, `invisible`, `domain`, `context`, `on_change`), each `group` in a `form` arch becomes `{label, fields}`, and a form without groups places all fields in one group (`addons/web/static/sdk/arch.js:176-216`).

**JWC-ARCH-012 — enriched search spec.** The shell MUST enrich the model search with `enrichSearchSpec(search, fields)`: when no filters exist, every `selection` field's declared options become filters `{name: "filter_<field>_<code>", string: "<label>: <text>", domain, separator: "/"}`, plus an `archived` filter when the model has an `active` field and no `archived` filter (`domain: "[('active','=',False)]"`, `context: "{'active_test': False}"`); when no group-bys exist, every `selection`/`many2one` field becomes a group-by candidate (`addons/web/static/runtime/shell.js:864-897`).

---

## 7. Backend Data Contracts

### 7.1 Endpoint table

All routes are served by `WebApp.handle` (`src/jodoo/core/web/WebApp.java:120-162`) and delegated to `WebClientProtocol.handle` (`src/jodoo/core/web/WebClientProtocol.java:62-90`). `GET`/`HEAD` only unless stated; every unknown path returns 404 `{"error":"unknown route"}` and a disallowed method returns 405 `{"error":"method not allowed"}`.

| Route | Method | Success payload | Source |
| :--- | :--- | :--- | :--- |
| `/web`, `/web/` | GET | SSR HTML shell with `#jodoo-hydration` | `src/jodoo/core/web/WebApp.java:131`; `SsrRenderer.render` |
| `/web/app.css`, `/web/app.js` | GET | addon static assets | `src/jodoo/core/web/WebApp.java:132-133` |
| `/web/apps` | GET | `{uid, generation, apps: [{id, menuId, name, xmlid, actionModel, actionId, webIcon, webIconData}]}` | `src/jodoo/core/web/WebApp.java:469-494` |
| `/web/bootstrap` | GET | apps + `menus`, `assets`, `qweb`, `compiled`, `esm` | `src/jodoo/core/web/WebApp.java:496-518` |
| `/web/view` | GET | `{uid, generation, view: descriptor, fields}` | `src/jodoo/core/web/WebApp.java:520-556` |
| `/web/session` | GET / POST | `{uid, generation, version, db, models, activeApp, user, company, name, login, company_id, user_context, view_info}`; POST `{action:"set_uid", uid}` returns the session for the target uid | `src/jodoo/core/web/WebClientProtocol.java:67-70,146-201` |
| `/web/profile` | GET / POST | editable profile `{uid,id,name,email,phone,lang,tz,function,signature,fields,arch,ir}`; POST restricted to `PROFILE_EDITABLE` and the caller's own uid | `src/jodoo/core/web/WebClientProtocol.java:71-72,223-285` |
| `/web/action/load` | GET | descriptor + `executable: true` (+ `close: true`) | `src/jodoo/core/web/WebClientProtocol.java:296-355` |
| `/web/action/run` | POST | `{result, generation}` | `src/jodoo/core/web/WebClientProtocol.java:565-596` |
| `/web/action/load_breadcrumbs` | POST | `{uid, actions: [{display_name} | {error}]}` | `src/jodoo/core/web/WebClientProtocol.java:367-492` |
| `/web/action/bindings` | GET | `{actions: [...]}` | `src/jodoo/core/web/WebClientProtocol.java:286-295` |
| `/web/action/report` | POST | report document descriptor / URL | `src/jodoo/core/web/WebClientProtocol.java:493-564` |
| `/web/dataset/search_read` | GET | `{records, length, total, generation, fields, chatter}` | `src/jodoo/core/web/WebClientProtocol.java:597-641` |
| `/web/dataset/call_kw` | POST | `{result, generation}` | `src/jodoo/core/web/WebClientProtocol.java:642-684` |
| `/web/dataset/onchange` | POST | `{result, generation}` | `src/jodoo/core/web/WebClientProtocol.java:685-806` |
| `/web/dataset/load_views` | GET | `{views, models, fields, generation, filters, groupby, chatter}` | `src/jodoo/core/web/WebClientProtocol.java:807-848` |
| `/web/dataset/read_group` | GET | `{groups, generation, fields}` | `src/jodoo/core/web/WebClientProtocol.java:850-870` |
| `/jsonrpc` | POST | JSON-RPC 2.0 method call (`call_kw` namespace) | `addons/web/static/sdk/rpc.js:113-125`; `src/jodoo/core/web/` JSON-RPC server |
| `/web/content`, `/web/content/<id>` | GET | attachment content | `src/jodoo/core/web/WebApp.java:148-152,389-430` |

### 7.2 Contracts and errors

**JWC-DATA-001 — response envelope.** `call_kw`, `onchange`, `action_run`, and `session POST` MUST return `{"result": ..., "generation": ...}`; dataset endpoints MUST return their documented flat shapes with `generation`. The RPC client MUST unwrap `payload.result` when defined, otherwise return the payload, and MUST parse server errors through `parseError`: status 403 or messages matching `access|forbidden|denied` become `JodooAccessError`, messages matching `invalid|validation|unknown|required` become `JodooValidationError`, everything else becomes `JodooError`; a network failure MUST become `ConnectionLostError("Connection lost. Check your network or server.")` (`addons/web/static/sdk/rpc.js:5-40,63-99`; OWCS `WCR-ORM-003`).

**JWC-DATA-002 — dataset read semantics.** `searchRead` MUST return `records, length, total, generation, fields, chatter` with `domain` parsed from JSON, `sort` restricted to safe field ordering, `limit`/`offset` non-negative, and fields limited to the caller's visible field set (`src/jodoo/core/web/WebClientProtocol.java:597-641,982-1004`); `read_group` MUST require a non-empty group-by list and return group rows carrying `__domain` for expansion (`addons/web/static/runtime/list-view.js` `loadGroupItems`, `src/jodoo/core/web/WebClientProtocol.java:850-870`). `call_kw` MUST serve create/write/unlink on meta-models through `MetaAdmin.handleRpc` and other methods through the registry dispatch, returning 403 for `AccessError` and 400 for invalid arguments (`src/jodoo/core/web/WebClientProtocol.java:642-684`).

**JWC-DATA-003 — session contract.** `/web/session` MUST return the caller's user (`id, name, login, company_id`), company (`id, name, currency_id`), `user_context` with `lang` and `uid`, and `view_info` mapping every installed view type except `qweb`/`card` to `{multi_record: type != "form"}` (`src/jodoo/core/web/WebClientProtocol.java:162-222`). `set_uid` MUST validate the requested uid against the known users and return the session for that uid (`src/jodoo/core/web/WebClientProtocol.java:146-159`).

**JWC-DATA-004 — generation propagation.** Every dataset/session payload carrying `generation` MUST be observed by the client: a changed generation MUST update the session and shell store, refresh the displayed `UID ... / generation ...` status, and notify `"Registry generation <g> is now active"` (`addons/web/static/app.js` `watchGeneration`, `noteGeneration`). Stale responses carrying an older generation MUST NOT overwrite state introduced by a newer generation.

**JWC-DATA-005 — ACL boundary.** Every dataset and action endpoint MUST enforce the caller's model and field ACLs: 403 on access errors, filtered `fields` maps for group-restricted fields (`visibleFields`/`filterFields`), and model-read checks before view, action, and breadcrumb reads (`src/jodoo/core/web/WebClientProtocol.java:820-845,296-355`; `src/jodoo/core/web/WebApp.java:531-535`). The client MUST NOT rely on hidden fields being absent from the schema for security.

**JWC-DATA-006 — Gherkin linkage.** Observable client behaviour MUST be described in `features/webclient.feature`; the OWCS view and action scenarios there MUST stay aligned with the requirement IDs in §9 and with the JavaScript assertions in `test/js/view-spec.test.js`, `test/js/action-spec.test.js`, and `test/js/navbar-spec.test.js`.

---

## 8. Compatibility Boundaries

### 8.1 Replaceable versus preserved

Following OWCS §8.1: jodoo MAY replace the presentation of shell surfaces and views, their CSS, and the renderer markup inside `data-region` blocks. jodoo MUST preserve the identity surface listed in P3, the registry categories and keys, the service names, the action manager dispatch surface, the `View`/`WithSearch`/`Controller`/`Renderer` chain, the `js_class` keys, the `descr.props` chain, and the data attributes documented in §2 and §5.

### 8.2 jodoo departures from OWCS

| OWCS requirement | OWCS behaviour | jodoo behaviour |
| :--- | :--- | :--- |
| `WCR-MODULE-001` | duplicate `define` ignored | duplicate `define` throws `module already defined` (`addons/web/static/sdk/loader.js:46`) |
| `WCR-REGISTRY-001` | duplicate `add` throws `DuplicatedKeyError` unless `force` | duplicate `add` overwrites and emits `UPDATE {key, created:false}` (`addons/web/static/sdk/registry.js:22-29`) |
| `WCR-REGISTRY-003` | `force` without `sequence` preserves prior sequence | sequence is re-read from options (default 50) on every `add` |
| `WCR-REGISTRY-006` | `get` of missing key throws | `get` returns `null` (`addons/web/static/sdk/registry.js:55`) |
| `WCR-PATCH-004` | prototype patches non-enumerable | patched properties enumerable |
| `WCR-SERVICE-001..005` | layered async service startup | lazy service container (`sdk.services`) constructed on first `get` |
| `WCR-ORM-001` | server error becomes `RPCError` | `JodooError` hierarchy with `status`/`data` and access/validation subtypes (`addons/web/static/sdk/rpc.js:5-40`) |
| `WCR-ORM-004` | `call_kw` URL `/web/dataset/call_kw/<model>/<method>` | `POST /web/dataset/call_kw` with `{model, method, args, kwargs}` body (plus `/jsonrpc` for JSON-RPC) |
| §13.1 `get_views_result` | `views` records and `models` maps follow Odoo shape | jodoo adds `ir`, `xmlid`, `arch_prev`, `postprocess`, `models` and `view_info` at `/web/session` (`src/jodoo/core/web/WebClientProtocol.java:807-848`) |
| §13.2 `action_run_result` | returned action flow controlled by Odoo server | jodoo normalises falsy server results to `ir.actions.act_window_close` (`addons/web/static/sdk/action.js:225-236`) |
| §13.3 `web_menus` | `web_menus` keyed map with `appID`/`actionID`/`actionPath` | `{root: "root", menus: {...}}` with `app_id`, `action_model`, `action_id`, no `actionPath` or icon mimetype (`src/jodoo/core/ir/MenuService.java:90-107`) |
| §13.3 IndexedDB menu cache | `load_web_menus` cached in IndexedDB | no client menu cache; menus come from `/web/bootstrap` and `/web/apps` |
| §13.5 shell replacement | OWL shell replaceable | jodoo shell is replaceable through `chrome.*` surfaces and `ShellOutlet`; no OWL runtime exists |
| OWL/`eval`/template compiler | OWL component model and QWeb compilation | custom `Component` string-HTML rendering with no `eval`/`new Function`; QWeb templates limited to `<t t-name>` + `t-esc` islands (`addons/web/static/runtime/index.js`) |

### 8.3 Version applicability

jodoo targets its own current runtime, not Odoo 20.0 OWL. OWCS requirements cited here are alignment anchors for terms, identity keys, and data contracts; where this document marks an "(implementation difference)", the jodoo column is normative. Addons written for Odoo that rely on OWL internals, `eval`-based arch expressions, external assets, or IndexedDB menu caching are not compatible with jodoo.

---

## 9. Requirement Index

| Area | IDs | OWCS anchor | Evidence / verification |
| :--- | :--- | :--- | :--- |
| Module, registry, patch, services | `JWC-MODULE-001…005`, `JWC-REGISTRY-001…005`, `JWC-SERVICE-001…002` | `WCR-MODULE-001…007`, `WCR-REGISTRY-001…008`, `WCR-PATCH-001…006`, `WCR-SERVICE-001…005`, `WCR-ENV-001` | `addons/web/static/sdk/loader.js`, `registry.js`, `shell.js`; `test/js/module-system.test.js`, `test/js/composition.test.js` |
| Client app, components, shell layout | `JWC-COMPONENT-001…004`, `JWC-STORE-001`, `JWC-SHELL-001…007`, `JWC-CHROME-001…005`, `JWC-NAVBAR-001…004`, `JWC-LAYOUT-001…003`, `JWC-COG-001`, `JWC-SEARCH-001`, `JWC-HYDRATE-001…003` | OWCS `§8.1`, `WCR-EXT-001…002` (error handler sequencing), systray/user_menuitem conventions | `addons/web/static/runtime/component.js`, `store.js`, `shell.js`, `chrome.js`, `navbar.js`, `control-panel.js`, `action-container.js`, `cog.js`, `search-view.js`; `addons/web/static/app.js`; `test/js/navbar-spec.test.js`, `test/js/shell.test.js`, `test/js/runtime.test.js`, `test/js/app-runtime.test.js`, `test/js/composition.test.js`, `test/js/app-contract.test.js` |
| Menu system | `JWC-MENU-001…006` | OWCS `§13.3 menu_payload` | `src/jodoo/core/ir/MenuService.java`, `src/jodoo/core/web/WebApp.java:469-518`, `addons/web/static/runtime/menu.js`, `chrome.js`; `features/webclient.feature` |
| Action system | `JWC-ACTION-001…015` | `WCR-ACTION-001…006`, OWCS `§13.2` | `src/jodoo/core/ir/ActionService.java`, `src/jodoo/core/web/WebClientProtocol.java`, `addons/web/static/sdk/action.js`, `addons/web/static/app.js`; `test/js/action-spec.test.js` |
| View system | `JWC-VIEW-001…021` | `WCR-VIEW-001…006`, OWCS `§13.1` | `src/jodoo/core/ir/ViewService.java`, `src/jodoo/core/web/WebClientProtocol.java:807-870`, `addons/web/static/runtime/view.js`, built-in `*-view.js`, `widgets.js`; `test/js/view-spec.test.js`, `test/js/runtime.test.js`, `test/js/search.test.js`, `test/js/arch.test.js` |
| View arch | `JWC-ARCH-001…012` | OWCS `§6`, `§12.2` | `src/jodoo/core/ir/ViewService.java`, `ViewIrCompiler.java`, `addons/web/static/sdk/arch.js`, `modifiers.js`, `addons/web/static/runtime/shell.js:864-897`; `test/js/arch.test.js` |
| Data contracts and ACL | `JWC-DATA-001…006` | `WCR-ORM-001…004`, OWCS `§13` | `src/jodoo/core/web/WebClientProtocol.java`, `SsrRenderer.java`, `addons/web/static/sdk/rpc.js`, `orm.js`, `session.js`, `addons/web/static/app.js`; `test/js/client.test.js`, `test/js/orm.test.js`, `test/js/attachments.test.js`, `features/webclient.feature` |

Total: 101 requirements (101 identifiers, each defined once in the corresponding section). Verifying commands:

```bash
./run-tests.sh
./run-js-tests.sh
```
