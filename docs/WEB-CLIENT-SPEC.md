# Web Client Specification — Odoo 20.0 Compatibility Profile

This document defines the normative contract of the jodoo browser web client as a 100% Odoo 20.0-compatible client. It adopts the Odoo Web Client Specification (OWS) requirement set and normative data contracts as the conformance target, and restates the Odoo menu, view-arch, component, shell and client-layout semantics that OWS carries in its grammar and data contracts. The current jodoo implementation does not yet meet this contract in full; every known deviation is recorded as a non-conformance in §8, never as an alternate permitted behaviour.

## Preamble

### P1. Scope and conformance target

The target is full compatibility with the Odoo 20.0 web client for both the browser client and the backend payloads it consumes. Conformance means all of the following hold at once:

1. Every OWS requirement `WCR-MODULE-001…007`, `WCR-REGISTRY-001…008`, `WCR-PATCH-001…006`, `WCR-SERVICE-001…005`, `WCR-ENV-001`, `WCR-ACTION-001…006`, `WCR-VIEW-001…006`, `WCR-ORM-001…004`, and `WCR-EXT-001…002` is satisfied.
2. Every Odoo 20.0 normative data contract in OWS §13.1–§13.5 is honoured, and the declarative call-surface grammar in OWS §12.2 is respected.
3. The `JWC-*` requirements in this document, which decompose the Odoo menu, view-arch, client-application and ancillary data contracts into testable clauses, are satisfied.
4. The compatibility boundaries of OWS §8.1–§8.3 hold: presentation may be replaced, the identity and extension surface may not.

Delivery layers in the current jodoo tree (implementation mechanics, not additional contract):

| Layer | Location | Role |
| :--- | :--- | :--- |
| Semantic SDK | `addons/web/static/sdk/*.js` | Registry, module loader, patch, action manager, arch compiler, modifiers, search manager, RPC, ORM records, onchange, event bus (`window.jodooSDK`). |
| Component runtime | `addons/web/static/runtime/*.js` | Component base class, field components by type (`fields.js`), widget overrides and formatters (`widgets.js`), stores, view stack, built-in views, shell chrome, shell UI, addon bridge (`window.jodooRuntime`). |
| Application composition root | `addons/web/static/app.js` | Session bootstrap, service/registry wiring, hash routing, action dispatcher, asset loading, islands, realtime bus. |
| Backend | `src/jodoo/core/web/WebApp.java`, `WebClientProtocol.java`, `SsrRenderer.java`; `src/jodoo/core/ir/ViewService.java`, `ViewIrCompiler.java`, `ActionService.java`, `MenuService.java` | Routes, view inheritance, action/menu descriptors and payloads. |

### P2. Normative language

`MUST`, `MUST NOT`, `SHOULD`, and `MAY` carry their RFC 2119/8174 meaning. `WCR-*` identifiers are OWS requirements reproduced here as mandatory; `JWC-*` identifiers are this document's requirements derived from the Odoo 20.0 grammar and data contracts. Requirement identifiers are stable and are defined once in the sections below and indexed in §9.

### P3. Conformance and framework neutrality

A conforming client MUST satisfy this document regardless of its internal framework. A non-OWL implementation MAY be used only when every addressing point, signature and identity relation of the OWS runtime substrate (§2.1, §8.1) is preserved, because shipped Odoo modules address those points by identity (OWS §8.1, §13.5 `runtime_substrate`). Visual appearance, CSS, shell chrome implementation and view rendering markup MAY differ; the surfaces listed in §8.1 MUST NOT be renamed, removed or re-identified.

In addition to the Odoo compatibility contract, this document defines the client architecture baseline: responsive layout and input modality (`JWC-LAYOUT-004`), templated componentization and composition (`JWC-COMP-004…006`), and effect-driven reactivity with keyed patching (`JWC-REACT-001…004`). These clauses are framework-neutral: they bind every implementation, including a replacement shell under `JWC-SHELL-001`, and do not alter OWS addressing points or the data contracts in §3–§7.

### P4. Identity, presentation and extension mounts

A conforming client MUST preserve both Odoo extension mounts (OWS §8.2): append via `registry.add` in the canonical categories and modify via `patch` on stable, actually-rendered class identities. Removing or renaming a class that shipped modules patch breaks the modify mount and is a non-conformance. The replaceable surface is the shell: chrome, layout (including view presentation), dialog framing and theming (OWS §13.5 `shell_surface`). The runtime substrate behind it is not replaceable: OWL component contract, registry categories, patch tool, services Resource, QWeb compiler directive whitelist, ORM plugin, and the view/field classes (OWS §13.5 `runtime_substrate`).

### P5. Data contracts are normative

The payloads of OWS §13.1–§13.4 are part of the contract, not descriptions: a client MUST read only those keys with those meanings, and a conforming backend MUST produce them. Unknown or renamed keys are non-conformances even when an implementation appears to work internally.

### P6. Specification version versus implementation status

This document states the target contract. §8 records the current jodoo implementation's conformance gaps truthfully. Neither the presence of a jodoo code path nor a passing internal test establishes Odoo conformance unless the tested behaviour is the contract specified here. Verification commands for the repository remain:

```bash
./run-tests.sh
./run-js-tests.sh
```

---

## 1. Runtime Substrate: Module System, Registry, Patch and Services

### 1.1 Module system

The client MUST establish the Odoo module loader binding (`odoo.define` / `odoo.loader`) as a single page-lifetime identity.

**WCR-MODULE-001 — duplicate definition ignored.** A module loader MUST ignore a duplicate `define(name, ...)` for a name already present in the factory registry, without overwriting the existing factory.

**WCR-MODULE-002 — dependencies ready before execution.** A module loader MUST NOT execute a module until every declared dependency is present in the loaded module map.

**WCR-MODULE-003 — singleton loader.** A module loader MUST ignore any subsequent initialization of the loader and MUST expose a single `odoo.define` / `odoo.loader` binder for the lifetime of the page.

**WCR-MODULE-004 — `module-started` dispatch timing.** A module loader MUST dispatch the `module-started` event only after the module value has been stored in the loaded module map, with `detail` carrying both `moduleName` and `module`.

**WCR-MODULE-005 — cycle detection and reporting.** A module loader MUST detect dependency cycles among pending jobs and MUST report them rather than deadlocking.

**WCR-MODULE-006 — `define` argument validation.** A module loader MUST reject a `define` call whose `name` is not a string, whose `deps` is not an array, or whose `factory` is not a function. The optional fourth `lazy` flag is accepted by the Odoo grammar (OWS §12.2).

**WCR-MODULE-007 — classified error reporting.** A module loader MUST classify load failures into the four categories `failed`, `missing`, `cycle`, and `unloaded` when reporting errors.

### 1.2 Registry

**WCR-REGISTRY-001 — duplicate key rejected.** A registry MUST throw `DuplicatedKeyError` when `add` is called with a key already present, unless the `force` option is set.

**WCR-REGISTRY-002 — default sequence 50.** A registry MUST assign a default sequence of `50` when `add` is called without a `sequence` option and no previous sequence exists.

**WCR-REGISTRY-003 — `force` preserves prior sequence.** A registry MUST preserve the previous sequence when a `force` overwrite is performed without an explicit `sequence` option.

**WCR-REGISTRY-004 — ascending sequence order.** A registry MUST return entries from `getAll` and `getEntries` ordered by ascending sequence number.

**WCR-REGISTRY-005 — insertion order for ties.** A registry MUST preserve insertion order for entries sharing the same sequence number.

**WCR-REGISTRY-006 — missing key rejected.** A registry MUST throw `KeyNotFoundError` when `get` is called with a missing key and fewer than two arguments.

**WCR-REGISTRY-007 — stable category instance.** A registry MUST return the same sub-registry instance for repeated `category` calls with the same subcategory name.

**WCR-REGISTRY-008 — change notification and cache invalidation.** A registry MUST trigger an `UPDATE` event on every `add` and `remove`, and MUST invalidate its sorted-element and sorted-entry caches on that event.

Canonical category names addressed by shipped module code (`views`, `fields`, `actions`, `actionHandlers`, `error_handlers`, `systray`, `services`, `view_widgets`, `formatters`) MUST be the same category instances that the runtime consumes. The canonical `fields` category holds widget overrides keyed by arch widget name; jodoo keeps default field components in the internal `field_components` category (`runtime.fieldComponentRegistry`), while field resolution still reads widget overrides from `fields` first (JWC-COMP-003).

### 1.3 Patch

**WCR-PATCH-001 — invocation-order application.** Patches MUST apply to a target in their invocation order, with each patch overwriting the corresponding property descriptor on the target.

**WCR-PATCH-002 — `super` resolves to prior version.** The `super` keyword inside a patched method MUST resolve to the property version from the immediately preceding patch state.

**WCR-PATCH-003 — string second argument rejected.** `patch` MUST reject a string second argument with an error.

**WCR-PATCH-004 — non-enumerable prototype properties.** `patch` MUST set patched properties to non-enumerable when the patch target is a class prototype.

**WCR-PATCH-005 — `unpatch` restoration and replay.** When the function returned by `patch` is called, it MUST restore the original property descriptors and re-apply the remaining patches in their insertion order.

**WCR-PATCH-006 — original descriptor recorded once.** `patch` MUST record a property's descriptor before its first patch and MUST NOT overwrite that record on subsequent patches of the same property.

### 1.4 Services and environment

**WCR-SERVICE-001 — dependency-topological startup.** A service runtime MUST start services in dependency-topological layers, creating each service only when all of its declared dependencies are already present in `env.services`.

**WCR-SERVICE-002 — unsatisfied dependencies block startup.** A service runtime MUST NOT start services whose dependencies cannot be satisfied, and MUST throw an error listing the unfinished services and their missing dependencies.

**WCR-SERVICE-003 — parallel within a layer, serial across layers.** A service runtime MUST start all ready services of a layer concurrently via `Promise.all` and MUST defer the next layer until the current layer's promises settle.

**WCR-SERVICE-004 — dependencies injected by argument.** A service runtime MUST pass each service's dependencies to its `start(env, dependencies)` call as an object keyed by dependency name, rather than requiring the service to read peer services from `env.services`.

**WCR-SERVICE-005 — startup-time dynamic registration captured.** A service runtime MUST capture services registered while startup is in progress by listening to the registry `UPDATE` event and enqueuing them for startup.

**WCR-ENV-001 — `env.services` canonical entry point.** A client environment MUST expose started services through an `env.services` object, initialized to empty before service startup.

**JWC-SERVICE-001 — plugin services Resource (OWS §13.4 `plugin_service_resource`).** The client MUST implement the OWL 3 `Resource<Plugin>` named `services`: a service is a `Plugin` subclass with static `id`, static `sequence`, `setup()`, and optional `static scoped(plugin, scope)`; the `PluginManager` MUST expose `config`, `plugins`, `ready`, `getPluginById(id)`, `getPlugin(Ctor)`, `startPlugin(Ctor)`, and `startPlugins(list)`; plugins MUST start in ascending sequence order; components MUST obtain scoped instances through `usePlugin(PluginClass)`; `services.add(PluginClass)` MUST register a plugin, and `use(item)` MUST bind the added item to the caller scope's destruction; `providePlugins(list, config)` MUST create a fresh plugin scope for a subtree. A legacy service alias MUST be published in `registry.category('services')` when Odoo modules call `useService(name)`.

**JWC-SERVICE-002 — global event bus (OWS §13.4 `event_bus_payload`).** The client MUST expose one stable global `EventBus` instance through `GlobalBusPlugin.bus`, with an optional configurable substitute via `useConfig('bus', instanceOf(EventBus).optional(...))`. `EnvBusBridgePlugin` MUST run at static sequence 1 and assign `env.bus = GlobalBusPlugin.bus`. `useBus(target, type, listener)` MUST subscribe on mount and unsubscribe on unmount. Event names are an open namespace; the bus contract fixes the channel and subscription lifetime, not per-event payload schema.

**JWC-SERVICE-003 — notifications and dialogs (OWS §13.4 `user_feedback_payload`).** The client MUST expose the `notification` and `dialog` service identities, by plugin or via the legacy `registry.category('services')` aliases that return the plugin instance. `notification.add(message, options)` MUST return a close function; options carry `type` (`warning|danger|success|info`), `title`, `sticky`, `buttons`, `autocloseDelay`, `onClose`; identical consecutive messages MUST be de-duplicated by closing the earlier notification. `dialog.add(dialogClass, props, options)` MUST return a remove function; options are `{onClose, rootRef, scope}`; dialogs MUST be held in a LIFO stack with activate/deactivate, rendered through the overlay plugin, with the modal-open body class applied. Notification and dialog semantics are not part of the replaceable shell.

---

## 2. Client Application: Component Model and Shell Layout

### 2.1 OWL component contract and runtime substrate

**JWC-COMP-001 — runtime substrate identity (OWS §13.5 `runtime_substrate`).** A conforming client MUST preserve the OWL component-model addressing points because shipped modules import them and patch the corresponding classes: the exported `Component` symbol; component props/reactivity and lifecycle semantics (`onWillStart`, `onMounted`, `onWillUpdateProps`, `onWillUnmount`, `useState`, `useEffect`, `useRef`, `useSubEnv`); slots; QWeb template compilation semantics; and the identity of the Odoo view/field classes so that `patch(ImportedClass.prototype, ...)` modifies the class instance actually rendered. A non-OWL framework MAY realize these substrate components only if every contracted addressing point, signature and identity relation holds; the framework choice is otherwise an implementation detail.

**JWC-COMP-002 — QWeb compiler and directive whitelist (OWS §13.1 `qweb_directive_set`, `compiled_template`, `arch_form_template`, `qweb_template_host`).** Templates and arch HTML MUST be compiled by a QWeb-to-component compiler whose directive whitelist is the active compiler's `OWL_DIRECTIVE_WHITELIST` (base whitelist extended by compiler subclasses; examples include `t-name`, `t-esc`, `t-out`, `t-set`, `t-value`, `t-if`, `t-else`, `t-elif`, `t-foreach`, `t-as`, `t-key`, `t-att.*`, `t-call`). A directive outside the whitelist MUST be reported (`Forbidden directive ... used in arch`) rather than silently accepted. Compiled templates MUST be cached by compiler name plus the template's outer HTML. A form view arch MUST be compiled as one template named `FormRenderer` (no `t-name` collection), with an optional `ButtonBox` sub-template; a QWeb-template-host view type is any registered description declaring a `Compiler` whose `ArchParser` collects `t-name` nodes into `templateDocs`; the `card` template in a card/kanban host is mandatory and its absence is an error, not a silent fallback.

**JWC-COMP-003 — field components and widget overrides.** Default field rendering MUST be registered by field type in `registry.category('field_components')` (`runtime.fieldComponentRegistry`): one component class per type, extending `runtime.FieldComponent`, declaring a QWeb template (`static template`, named `web.<Component>`) and a typed `static read(el)` with optional `static write(el, value, meta)`. An arch `widget` attribute MUST resolve a widget override registered by widget name in the canonical `fields` category (`runtime.widgetRegistry`) and MUST take precedence over the field-type default, forcing the field's behaviour and appearance while preserving the read/write value contract. Both paths MUST converge on `runtime.widgets.get/html/read/write/component` (widget override -> field-type default -> legacy plain object -> `char` fallback); `runtime.fields.*` MUST NOT consult widget overrides. Default field components MUST live in `addons/web/static/runtime/fields.js`; widget overrides and the `formatters` category MUST live in `addons/web/static/runtime/widgets.js`, with `fields.js` loading before `widgets.js`. All field markup MUST be produced from QWeb templates registered in `addons/web/static/src/xml/` with the allowed directives (`t-name`, `t-esc`, `t-out`, `t-if`, `t-elif`, `t-else`, `t-foreach`, `t-as`, `t-key`, `t-set`, `t-value`, `t-call`, `t-att-*`), no inline `style` attributes, and attacker-controlled values escaped (`safeHttpUrl` for links, `safeImageUrl` for images).

**JWC-COMP-004 — component composition and template files (mandatory).** Every rendered component MUST be composed from lower-level components rather than duplicating their markup or logic: high-level components own layout and orchestration only, mount children into `[data-slot="name"]` template hosts with `Component.add(child, "slot")` (or compose templates with `t-call` + `t-set`/`t-value`), and pass data through `props`/`env`; children MUST be independently mountable and MUST NOT query parent DOM or global `document`. `Component.patchHtml` MUST preserve live `[data-slot]` hosts across re-renders, and MUST add, update or remove slot hosts to match the next template, mounting or unmounting their child components accordingly (a slot host present in the next template MUST NOT be lost or skipped when `[data-region]` blocks are also patched). Component markup MUST live in external template files under `addons/web/static/src/xml/*.xml` (`web.<Component>`) or `addons/<name>/static/src/xml/*.xml` (`<addon>.<Component>`), be declared in the bundle assets and registered into `runtime.templates` by `t-name` before component JS executes, and be referenced via `static get template()`. Components MUST NOT build structural markup through JS string concatenation, template literals or `innerHTML`. JS may only supply data, escaping and `runtime.markSafe()` helper fragments for leaf inline content (text, badges, icons, formatted cells); lists, tables, forms, dialogs, buttons and any element carrying event or extension hooks MUST be emitted by template markup through `t-foreach`/`t-if`/`t-call` or child components, not returned as HTML strings. A parent component MUST NOT clear, replace or directly mutate a mounted child's DOM; it mounts, updates and unmounts children only through `data-slot` hosts and the child lifecycle. Templates MUST remain extensible through stable `t-name` partials (`t-call`), `data-slot` hosts, `data-region` blocks and same-name template registration or a subclass overriding `static get template()`, without editing component logic; inheritance is reserved for registry class contracts, not structural reuse.

**JWC-COMP-005 — explicit props update lifecycle.** When a parent supplies changed props to a mounted child, the client MUST deliver the next props through an explicit update hook (`onWillUpdateProps`) before the child re-renders, and re-render or update effects only after the hook completes. Child props MUST be treated as read-only by the child; a parent MUST NOT mutate a child's `props` object in place or reach into child internals to force an update. Updating props MUST NOT unmount the child or discard its local state unless its key or template identity changes.

**JWC-COMP-006 — component error containment.** A render, lifecycle, effect or event-handler failure inside a component MUST be reported (at least `console.error` with the component/template identity and the error) and MUST NOT leave the workspace silently blank or corrupt sibling components. A component MUST provide an error hook or boundary (`onError` or error component) that renders a contained fallback for the failing subtree while preserving shell navigation, notifications and unaffected siblings. An error in one component MUST NOT suppress subsequent updates to healthy components.

### 2.2 Shell surface and replacement boundaries

**JWC-SHELL-001 — shell surface definition (OWS §13.5 `shell_surface`).** The replaceable shell comprises four parts: `chrome` (top bar, navigation menu, app switcher, systray, status and branding frame), `layout` (placement and visual arrangement of shell around view/action content, including view presentation markup), `dialog_framing` (visual frame of dialogs only), and `theming` (colors, typography, iconography). A host (including a desktop webview) MAY replace this surface. The replacement MUST NOT alter the runtime substrate, action dispatch, dialog/notification semantics, or the data contracts in §3–§7.

**JWC-SHELL-002 — preserved identity surface.** A conforming client MUST preserve, without renaming: the `odoo.define`/loader binding; registry categories and keys (`views`, `fields`, `actions`, `actionHandlers`, `error_handlers`, `systray`, `services`, `view_widgets`, `formatters`, `error_dialogs`, `error_notifications`); class identities `View`, `WithSearch`, `Controller`, `Renderer`, `ArchParser` and the registered view/field classes; the `patch` mechanism; `env.services`; the `call_kw` URL contract; the OWL component contract; services Resource and plugins; the global bus; and the notification/dialog service identities.

**JWC-SHELL-003 — extension mounts (OWS §13.5 `extension_mount`).** A conforming client MUST support both extension modes on stable, rendered identities: append (for example `registry.category('views').add(...)`, `registry.category('fields').add(...)`, `registry.category('view_widgets').add(...)`, `registry.category('services').add(...)`) and modify (`patch(ImportedClass.prototype, ...)`). It MUST NOT hard-code an allowlist of extension keys that excludes keys defined by shipped modules.

### 2.3 Layout and interaction composition

**JWC-LAYOUT-001 — shell chrome and workspace.** The client layout MUST provide a top bar / navbar region containing the app switcher (Home), the menu sections for the active application, the systray and the user menu; a workspace region hosting the active action (view content, control panel, search view); dialog framing for dialogs and modal actions; and theming. The visual arrangement of these regions is replaceable under JWC-SHELL-001; their functional responsibilities MUST remain. Menus MUST remain directly usable in the top bar, and the app switcher MUST open only the application drawer/Home without simultaneously opening menu menus.

**JWC-LAYOUT-002 — app switcher, Home and systray.** Home MUST show the application list, hide the navbar brand, breadcrumbs and menu sections, and keep the systray visible. Selecting an application MUST close Home, set the active application and brand title, and open the application's first actionable menu action (§3.4). Menus MUST render in the navbar for the active application and MUST close on outside click, `Escape`, and activation.

**JWC-LAYOUT-003 — dialogs and notifications are services.** Dialogs, modal client actions and notifications MUST be presented through the `dialog` and `notification` services described in JWC-SERVICE-003 and must follow their stacking and deduplication contracts. Presentation inside the shell is replaceable; service keys, add/close signatures and the LIFO dialog stack are not.

**JWC-LAYOUT-004 — responsive layout and input modality.** The layout MUST adapt across at least three viewport classes — compact (below 600 CSS px), medium (600–1023 CSS px) and wide (1024 CSS px and above) — using viewport or container queries, and MUST NOT produce document-level horizontal overflow for list, form, kanban, search and control-panel surfaces at 360, 768 and 1280 CSS px (wide tables and kanban columns MAY scroll within their own container). A form MUST collapse to a single field column on compact viewports. Primary actions and record actions MUST be operable without hover: controls MUST NOT be hidden behind hover-only selectors on coarse-pointer or touch devices, and actions MAY move to an always-visible overflow menu. Navigation (application menus, tabs, user and systray menus) MUST collapse to a touch-operable drawer or overflow menu on compact viewports, dropdown and popover placement MUST stay within the viewport, and primary interactive controls SHOULD expose a target of at least 44 × 44 CSS px on coarse-pointer devices. A replacement shell under `JWC-SHELL-001` MUST satisfy the same obligations. Choosing an alternative presentation through `mobile_view_mode` (JWC-ACTION-001) and the `mobile` view option (JWC-VIEW-004) MAY be used on compact viewports but does not waive the reflow obligations above.

### 2.4 Reactivity, keyed patching and diagnostics

**JWC-REACT-001 — fine-grained state, derived values and effect-driven rendering.** Component state (`useState`), props, reactive stores and reactive records MUST notify dependents by property or field key; a change to one key MUST update only effects and components that read that key. Derived values MUST be cached (`useComputed`/`computed`) and recomputed only when an observed dependency changes. The component runtime MUST render or patch state changes through effects; callers MUST NOT be required to invoke render manually or mutate DOM directly after a state change. Effects, subscriptions and computed values created in a component scope MUST be disposed on unmount.

**JWC-REACT-002 — batched scheduling and observable failure.** Mutations performed in the same turn MUST be batched and flushed once at a deterministic microtask boundary, with each affected effect running at most once per settled dependency change per flush. If an effect reaches a rerun or cycle limit, or a flush does not settle, the runtime MUST report a diagnostic error containing the effect or component identity instead of silently dropping queued work. Errors thrown by effects, render or lifecycle hooks MUST be routed to the component error hook (`JWC-COMP-006`). A non-settling flush MUST NOT block subsequent user input or updates indefinitely.

**JWC-REACT-003 — keyed template reconciliation.** A keyed iteration (`t-foreach` with `t-key`) MUST reuse the DOM node and component instance of every unchanged key across re-renders; insert, remove, reorder, sort or filter MUST move or keep unchanged items rather than recreate them, preserving focus, selection, scroll position and local component state. `t-call` partials and `[data-slot]` child components MUST likewise be reused across parent re-renders when their slot name and identity are unchanged. A template patch MUST only replace the DOM whose data or structure actually changed; whole-container `innerHTML` replacement is permitted only on initial mount or when the container identity changes.

**JWC-REACT-004 — reactive records and cache invalidation.** A reactive record proxy MUST track reads per field key and notify on write and silent-write, and `discard` MUST invalidate dependent reads. Derived caches such as `display_name`/`name_get` label maps MUST either be keyed by the record's reactive version and re-read on change or subscribe to the same invalidation, so a record update, onchange result or registry/template change cannot leave stale labels or stale derived values rendered. A record update MUST NOT require a full view reload to refresh dependent fields and labels.

---

## 3. Menu System

### 3.1 Backend menu model and payload

**JWC-MENU-001 — `web_menus` payload (OWS §13.3 `menu_payload`).** `load_menus(debug)` / the `web_menus` data contract MUST produce a `web_menus` map keyed by menu id plus the synthetic key `'root'`. Every `menu_record` MUST carry `id` (`int` or `'root'`), `name`, `children` (list of child menu ids; `root.children` is the application list), `appID` (int or false; false on root), `xmlid` (external id; empty string on root), `actionID` (int or false; an application inherits the first actionable descendant's action), `actionModel` (string or false), `actionPath` (string or false), `webIcon` (`'icon,color[,backgroundColor]'` or empty), `webIconData` (data URI/base64 or the default icon path), `webIconDataMimetype`, and `backgroundImage` (root-only). The backend endpoint is `/web/webclient/load_menus` (GET, fetch, `check_identity=False`), served from `ir.ui.menu.load_web_menus(debug)`.

**JWC-MENU-002 — menu derivation.** `load_menus` MUST exclude blacklisted and invisible menus, apply group/access filtering for the current user (union of the user's groups and implied groups), ignore inactive menus, sort children by `(sequence, id)`, assign `app_id` recursively to every descendant of a root menu, exclude menus orphaned by an inactive ancestor, and lift the first actionable descendant action to the application node. The six built-in `ir.ui.menu` fields used by Odoo (`name`, `active`, `sequence`, `parent_id`, `child_id`, `complete_name`, `web_icon`, `web_icon_data`, `action`) MUST retain their Odoo semantics.

**JWC-MENU-003 — client cache and selection semantics.** The client MUST cache the menu map per user/session in IndexedDB keyed by `{debug}` and refetch when `debug` changes. Menu selection MUST use `actionID`; switching the active application MUST use `appID` (`selectMenu` uses `actionID`, `setCurrentMenu` uses `appID`).

### 3.2 Client menu rendering and hierarchy

**JWC-MENU-004 — actionable hierarchy.** An application node's action is its own `actionID` when present, otherwise the first actionable child/descendant's action; each menu entry MUST preserve its action model/id pair, xmlid and children; a section without a direct action MUST render as a dropdown/grouping container whose entries are actionable children; a click on an actionable entry MUST load and dispatch its action through the action system (§4). No menu entry may require a jodoo-specific payload conversion to be usable.

**JWC-MENU-005 — Home, app switcher and menu visibility.** Home (`webclient` home screen) MUST show apps and keep the systray; the navbar MUST show the active app's top-level menus as dropdown sections (nested entries in submenus), with accessible roles/attributes and keyboard dismissal. A menu click MUST open the corresponding action target; menu visibility MUST remain driven by the `web_menus` payload, not by a client-side copy of the menu model.

---

## 4. Action System

### 4.1 Action dispatch requirements (OWS §5)

**WCR-ACTION-001 — last request wins.** A client action runtime MUST adopt only the result of the most recent `doAction` request when multiple requests are in flight, using last-request-wins semantics.

**WCR-ACTION-002 — unknown type rejected.** A client action runtime MUST throw an error for an action type that matches neither a built-in case nor a registered extension handler, and MUST NOT silently ignore it.

**WCR-ACTION-003 — built-in type coverage.** A client action runtime MUST dispatch each of the six built-in action types `act_url`, `act_window`, `act_window_close`, `client`, `server`, and `report` to its corresponding executor.

**WCR-ACTION-004 — uncommitted-changes check before navigation.** A client action runtime MUST check for uncommitted changes before executing an `ir.actions.act_window` action with `target !== "new"` and no `newWindow` option, and MUST abort if the check does not permit proceeding.

**WCR-ACTION-005 — client action resolution via registry tag.** A client action runtime MUST resolve client actions by their tag through the `actions` registry, and MUST NOT hard-code client action tags.

**WCR-ACTION-006 — extension types via handler registry.** A client action runtime MUST route extension action types through `actionHandlersRegistry` without modifying the built-in dispatch switch.

### 4.2 Odoo action data contracts (OWS §13.2)

**JWC-ACTION-001 — `action_act_window` shape.** An `ir.actions.act_window` descriptor MUST carry `type` (`'ir.actions.act_window'`), `res_model` (required string), `view_mode` (required string, default `'list,form'`, no duplicate modes and no spaces), `views` (computed ordered `[view_id, view_mode]` pairs), `target` (enum `current`, `new`, `fullscreen`, `main`; default `current`), `res_id`, `domain` (Python expression string), `context` (Python expression string, default `'{}'`), `search_view_id`, `limit` (default 80), `view_id`, `view_ids`, `mobile_view_mode` (default `'kanban'`), `group_ids`, `cache` (default true), `filter`, `usage`, and `embedded_action_ids`. `ir.actions.act_url` carries `url` and `target` (`new`, `self`, `download`); `ir.actions.client` carries `tag`, `target`, `res_model`, `context`, `params`; `ir.actions.server` carries server-action fields; `ir.actions.report` carries `report_name`, `report_type`, `print_report_name`, `attachment`, `attachment_use`, `multi` and binding fields.

**JWC-ACTION-002 — `action_views_ordering`.** View ordering MUST be: explicit `view_ids` pairs sorted by sequence first; then missing `view_mode` entries appended as `[false, mode]`; then the `view_id`'s mode moved to the front of the resulting list. `view_mode` MUST NOT contain duplicate modes or spaces.

**JWC-ACTION-003 — `action_type_union` open set.** The six built-in action types are fixed dispatch branches, not a closed allow-list. A client MUST accept any action type that has a handler registered in `actionHandlersRegistry`; an unmatched type MUST error (WCR-ACTION-002). Adding an action type MUST require only one handler registration and no edit to the contract.

**JWC-ACTION-004 — `action_load_result`.** The backend `/web/action/load(action_id, context?)` MUST accept an integer id, a dotted xmlid, or an action path string; an int is used directly, a dotted string resolves by xmlid, an undotted string is searched on `ir.actions.actions.path`; a missing action raises `MissingActionError`. The result MUST be a cleaned action descriptor dict for the resolved action (`act_window` via `_get_action_dict()`, other models via plain read), otherwise `False`. On the client, a string that names an `actions`-registry key MUST short-circuit the RPC to `{target: 'current', tag, type: 'ir.actions.client'}`, a loaded action MUST have `help` upgraded to markup and be copied before dispatch, and the load SHOULD be disk-cached.

**JWC-ACTION-005 — `action_run_result`.** `/web/action/run(action_id, context?)` runs an `ir.actions.server` action and MUST return the cleaned action descriptor dict when the server action returns one, otherwise `False`. A falsy result MUST be replaced client-side by `{type: 'ir.actions.act_window_close'}`; `help` MUST be upgraded to markup; a missing `path` MUST inherit the invoking action's `path` before the result re-enters `doAction`.

**JWC-ACTION-006 — `action_breadcrumbs_result`.** `/web/action/load_breadcrumbs(actions)` MUST return one result entry per submitted controller descriptor, in order: `{display_name: string}` on success or `{error: string}` for `MissingActionError`, `MissingError` or `AccessError`. A server action without a `path` yields an error entry; a client action repeated across consecutive multi-record controllers yields an error entry; `resId == 'new'` yields display name `'New'`; `resId` on a `res_model` yields that record's display name; a model with at least one non-form/non-search view yields the action display name; a model without `resId` or a descriptor with neither action nor model is a `BadRequest`. The client MUST cache results by the picked `{action, model, resId}` and merge successful entries into controller breadcrumbs.

**JWC-ACTION-007 — `action_context_keys`.** When forwarding an action to another action, the client MUST exclude context keys matching `^(default_|search_default_|show_|.*_view_ref$|group_by$|active_ids?$|orderedBy$)`; it MUST also strip `current_embedded_action_id`, `parent_action_embedded_actions`, `parent_action_id`, and `from_embedded_action` unless the request is flagged `isEmbeddedAction`.

**JWC-ACTION-008 — `call_button_result`.** `/web/dataset/call_button/<model>/<method>` MUST invoke an object button method with positional `args` (typically record ids) and `kwargs` context; a returned dict with a non-empty `type` is returned as the cleaned action descriptor, and a non-dict, empty-string type, or otherwise non-action return MUST be `False`.

### 4.3 Target and navigation semantics

**JWC-ACTION-009 — targets and view_mode honouring.** The `target` enum of `act_window` MUST drive presentation: `current` opens in the current content area, `new` opens a dialog, `fullscreen` opens a fullscreen target, and `main` replaces the main application area; the first `view_mode` entry MUST determine the initial view unless a deep link/view id or a record (`res_id`) overrides it. Client action tags MUST be resolved from the `actions` registry, never hard-coded, and a client action's `params`/`context` MUST be parsed as Odoo dictionaries before being passed to the component.

---

## 5. View System

### 5.1 View stack requirements (OWS §6)

**WCR-VIEW-001 — four prop validations.** A client `View` MUST validate at setup that `resModel` and `type` props are present, that `arch` and `fields` are supplied together, and that `searchViewArch` and `searchViewFields` are supplied together, throwing on violation.

**WCR-VIEW-002 — initial load in `willStart`.** A client `View` MUST perform its initial view loading during the `willStart` phase via `loadView(props)`.

**WCR-VIEW-003 — reload on arch/type/resModel change.** A client `View` MUST re-run `loadView` when any of `arch`, `type`, or `resModel` props change, and MUST NOT re-run it for changes limited to search keys.

**WCR-VIEW-004 — descriptor `props` hook.** A client `View` MUST invoke the view descriptor's `props(viewProps, descr, config)` hook, when defined, to compute final controller props.

**WCR-VIEW-005 — Controller from descriptor.** A client `View` MUST obtain its Controller component from the view descriptor (`descr.Controller`) rather than importing a fixed Controller class, and MUST compose the search layer through the fixed `WithSearch` component.

**WCR-VIEW-006 — view-stack identity preserved.** A compatible client MUST preserve the view-stack identity surface — the `View` / descriptor chain, `js_class` registry keys, and the `descr.props()` chain — as modules address these by identity; it MAY replace view presentation (renderer appearance).

### 5.2 View types, descriptions and data contracts (OWS §13.1)

**JWC-VIEW-001 — `view_type_domain` open set.** View types are an open set: a `view_type` is valid iff its key appears in `session.view_info` and a views-registry description resolves for it (possibly after loading a lazy bundle once). `session.view_info` MUST be built from `ir.ui.view` type selection plus every installed module's `_get_view_info()` extension; `card` and `qweb` MUST be excluded from `session.view_info` (never client view types). The client MUST NOT carry a closed allowlist of view types or arch shapes. The authoritative backend rule is Odoo `ir_ui_view._get_view_info()`.

**JWC-VIEW-002 — `custom_arch` registration and parsing.** A view type registers a view description in `registry.category('views')` keyed by its view type; selection of a description uses `js_class` on the arch root, else `props.js_class`, else the view type. Each description MUST declare validation fields: `type` (must be in `session.view_info`), `Controller` (component class, mandatory), optional `ArchParser`, `Renderer`, `Model`, `Compiler`, and `props`. `props(genericProps, view)` MUST call `new ArchParser().parse(arch, relatedModels, resModel)` and return `archInfo`; the `archInfo` shape is open and owned by the registered `ArchParser` (a client MUST NOT assume a built-in shape for a custom type). If the views registry lacks the `js_class` description, the client MUST load the lazy backend bundle once and re-resolve before declaring the type unsupported.

**JWC-VIEW-003 — `get_views_result` and `view_descriptor`.** The view-loading response MUST have `{views: map<view_type, view_descriptor>, models: map<model, {fields: map<field_name, field_metadata>}>}` with optional `toolbar` (per view when `options.toolbar`) and `filters` (on `views.search` when `options.load_filters`). Each `view_descriptor` MUST carry `arch` (combined inherited XML), `id`, `model`, and `models` (`map<model, tuple<field_name>>`); the client MUST pop `models` out of each descriptor and aggregate into `get_views_result.models`. `get_view()` returns the same descriptor after access/debug post-processing. The client view service MUST produce `view_description = {fields, relatedModels, views: map<view_type, {arch, id, custom_view_id?, actionMenus?, irFilters?}>}`, renaming `toolbar` to `actionMenus` and `filters` to `irFilters`.

**JWC-VIEW-004 — `get_views_options`.** View loading MUST accept and honour the options `toolbar` (include contextual actions/print bindings), `load_filters` (include `ir.filters` on the search view), `action_id`, `embedded_action_id`, `embedded_parent_res_id`, `mobile` (use kanban for x2many on small screens), and `debug`. Only `context.lang` and `*_view_ref` context keys are forwarded to the backend `get_views` call. The response may depend only on the requested view types, access rights, view access rules, options, `context.lang`, and the `*_view_ref` keys.

**JWC-VIEW-005 — `field_metadata`.** Field metadata MUST carry the Odoo attribute family needed by widgets and views: `name`, `string`, `help`, `type`, `relation`, `relation_field`, `model_field`, `related`, `required`, `readonly`, `searchable`, `sortable`, `groupable`, `store`, `translate`, `trim`, `size`, `digits`, `min_display_digits`, `selection`, `domain`, `context`, `groups`, `currency_field`, `definition_record`, `definition_record_field`, `aggregator`, `change_default`, `falsy_value_label`, `group_expand`. Field type drives the widget family; `relation`/`selection` drive value rendering; `groups` gates visibility.

**JWC-VIEW-006 — `field_format_registry`.** Client display formatting MUST resolve through `registry.category('formatters')` with the 22 canonical keys `binary, boolean, char, date, datetime, float, float_factor, float_time, html, integer, json, many2one, many2one_reference, one2many, many2many, monetary, percentage, properties, properties_definition, reference, selection, text`. The 20 exported formatter functions must exist with their Odoo behaviour (`formatBinary`, `formatBoolean`, `formatChar`, `formatDate`, `formatDateTime`, `formatFloat`, `formatFloatFactor`, `formatDuration`, `formatFloatTime`, `formatInteger`, `formatMany2one`, `formatX2many`, `formatMonetary`, `formatPercentage`, `formatReference`, `formatMany2oneReference`, `formatSelection`, `formatText`, `formatHtml`, `formatJson`). A formatter MAY expose `extractOptions({attrs, options})` to derive display options from arch attributes and field metadata.

**JWC-VIEW-007 — `embedded_view_spec` and `subview_flags`.** An x2many/many2one field node carrying child view elements MUST be parsed as embedded subviews: `{views: map<view_type, archInfo>, viewMode (active subview or 'default'), relatedFields, limit (default 40)}`. Each child arch MUST be cloned before parsing so subviews are autonomous. `useSubView` on the field definition controls whether a full embedded subview is rendered (`true` for default one2many/many2many fields) or only related fields (`false` for list x2many fields). An embedded subview's `viewMode` uses the open `view_type_domain`.

**JWC-VIEW-008 — `search_view_result`, search item domain and filter records.** The search view descriptor MUST carry `arch` (default `'<search/>'`), `fields`, `filters` (`list<ir_filter_record>` when `load_filters`/`loadIrFilters` is set), and `viewId`. An `ir_filter_record` MUST carry `name`, `is_default`, `domain`, `context`, `sort`, `user_ids`, `action_id`, `embedded_action_id`, `embedded_parent_res_id`, with visibility scoping (`model`, action/embedded scope, `user_ids` in current user or shared). Search items have stable identity `{id, groupId, groupNumber}` and the open type domain (`field`, `filter`, `dateFilter`, `parentFilter`, `lazyParentFilter`, `relativeFilter`, `innerFilter`, `groupBy`, `dateGroupBy`, `favorite`, `field_property`, plus module registrations); `dateFilter`/`parentFilter` reduce to `filter` and `dateGroupBy` reduces to `groupBy`. Search state (`query`, `facets`, `domain`, `context`, `groupBy`, `orderBy`, `searchDomain`) MUST correspond to `search_query_state`; the default menu types are `filter`, `groupBy`, `favorite`, and the `favoriteMenu` registry accepts contributions.

**JWC-VIEW-009 — `view_type_family`.** View types classify into families (`record`: form/list/kanban/calendar/grid/gantt/hierarchy; `aggregate`: graph/pivot/cohort; `auxiliary`: search; `technical`: backend-only card/qweb) for orthogonal dimension prediction; family classification MUST NOT restrict view-type membership and an unknown family defaults to the record-family obligations. The search view is auxiliary: it drives filters/group-bys/favorites for a host record view and does not itself render records.

**JWC-VIEW-010 — view registry canon.** View descriptions, field widgets (including view widgets), renderers and formatters MUST be registered in the canonical categories the Odoo client uses (`views`, `fields`, `view_widgets`, `renderers`, `formatters`, `error_handlers`, `actions`, `actionHandlers`, `systray`, `services`). View descriptions MUST be resolvable from `registry.category('views')` by their `js_class` key and their type.

---

## 6. View Arch Semantics

### 6.1 Inheritance, postprocessing and expressions

**JWC-ARCH-001 — arch sources and inheritance.** An `ir.ui.view` carries `arch_db` (translated/DB arch), `arch_fs` (file-system arch), `arch_prev` (pre-postprocessed arch), `inherit_id`, `mode` (`primary`/`extension`, default `extension`), `priority`, `active`, and `postprocess`. The combined arch MUST be produced by applying active extension views through Odoo's inheritance semantics (xpath/position inheritance), resolving the requested view's own specs and its inheriting children in the same order as Odoo 20.0 `ir.ui.view` combination; a client MUST NOT rely on a private ordering that differs from Odoo. Parsing MUST disable DOCTYPE and external entity resolution.

**JWC-ARCH-002 — xpath specification positions.** Inheritance specs MUST support Odoo's five positions: `inside` (default, append children), `replace`, `before`, `after`, and `attributes` (child `<attribute name="..." value="..."/>` setting/removing attributes). The target is selected by an xpath `expr` or by element `name` (default `.//*[@name='...']`). `xpath`/`position` are valid only in extension views; an extension arch MUST contain at least one xpath/position specification. Validation failures MUST raise an error rather than silently producing an arch.

**JWC-ARCH-003 — postprocessing and translation.** Before delivering an arch to the client, the backend MUST apply user-language translation to user-visible arch attributes (`string`, `help`, `placeholder`, `title`, `confirm`, `sum`, `avg`, `tooltip`, and the other standard translatable view attributes), MUST remove elements whose `groups` attribute denies access to the caller (honouring group xmlids and superuser bypass), and MUST respect the view's `postprocess` flag. `arch_prev` MUST retain the pre-translation/pre-postprocess arch.

**JWC-ARCH-004 — `arch_field_expression`.** Python expressions in views and domains (carried by `domain`, `context`, `filter_domain`, and modifier attributes such as `invisible`, `readonly`, `required`, `attrs`, `states`) MUST be evaluated by the client with the full evaluation semantics of Odoo's expression evaluator over all context values plus the record values available to the client. A client MUST NOT substitute a reduced non-Python expression language that rejects or mis-evaluates valid Odoo view expressions.

### 6.2 Arch grammars (OWS §13.1)

**JWC-ARCH-005 — `arch_form`.** A form arch MUST parse root attributes `js_class`, `disable_autofocus`, `create`, `edit`, `delete`, `duplicate`, `string`, and the nodes `field` (`name`, `widget`, `readonly`, `required`, `invisible`, `domain`, `context`, `options`, `groups`, `force_save`), `widget` (`<widget name=.../>` into `widgetNodes`), `button` (`name`, `type`, `string`, `icon`, `class`), `sheet`, `group`, and `notebook` pages, producing at least `activeActions`, `autofocusFieldIds`, `disableAutofocus`, `fieldNodes`, `widgetNodes`, and `xmlDoc`.

**JWC-ARCH-006 — `arch_list`.** A list/tree arch MUST parse root attributes `editable`, `multi_edit`, `limit`, `count_limit`, `groups_limit`, `default_order`, `export_xlsx`, `group_create`, `group_edit`, `group_delete`, `decoration-*`, `create`, `edit`, `delete`, `duplicate`, `class`, and produce `activeActions` (`edit`, `create`, `delete`, `duplicate`, `exportXlsx`, `createGroup`, `editGroup`, `deleteGroup`). The registered baseline field/node semantics of the list arch parser (`list_arch_parser.js`) are the reference for attributes, decorations and group helpers.

**JWC-ARCH-007 — `arch_graph`, `arch_pivot`, `arch_calendar`.** `arch_graph` root attributes `type`, `order`, `string`, `disable_linking`, `stacked`, `cumulated`, `cumulated_start`; modes `bar`, `line`, `pie`; orders `ASC`, `DESC`, `asc`, `desc`, null; fields with `type='measure'` become measures (last wins, else `__count`), groupable fields become groupBy terms with `:interval` appended when an `interval` attribute exists, invisible fields are skipped, and `options` are evaluated; outputs are `fields`, `fieldAttrs`, `groupBy`, `measures`, `measure`, `mode`, `order`, `title`, `disableLinking`, `stacked`, `cumulated`, `cumulatedStart`. `arch_pivot` root attributes `disable_linking`, `default_order`, `string`, `display_quantity`; field rules `type='measure'` or `operator` → activeMeasures, `type='col'` → colGroupBys, `type='row'` → rowGroupBys, `interval` appended, `widget` recorded, invisible skipped; outputs `activeMeasures`, `colGroupBys`, `rowGroupBys`, `defaultOrder`, `fieldAttrs`, `widgets`, `disableLinking`, `displayQuantity`, `title`. `arch_calendar` root/field attributes include `date_start` (mandatory, `CalendarParseArchError` if missing), `date_stop` (defaults to `date_start`), `all_day`, `create_name_field`, `color`, `aggregate`, `scales` (`day|week|month|year`), `mode`, `create`, `delete`, `edit`, `schedule`, `event_limit`, `form_view_id`, `event_open_popup`, `hide_date`, `hide_time`, `js_class`, `month_overflow`, `multi_create_view`, `quick_create`, `quick_create_view_id`, `show_date_picker`, `show_unusual_days`; invalid `mode`, non-integer `event_limit`, or missing `date_start` raise `CalendarParseArchError`; outputs include `fieldMapping`, `fieldNames`, `filtersInfo`, `scale`, `scales`, `eventLimit`, `formViewId`, `canCreate`, `canDelete`, `canEdit`, `canSchedule`, `hasEditDialog`, `isDateHidden`, `isTimeHidden`, `monthOverflow`, `quickCreate`, `showDatePicker`, `showUnusualDays`, `popoverNode`, `popoverFieldNodes`.

**JWC-ARCH-008 — `arch_search` and search panel sections.** A search arch MUST parse `<search>` with children `<field>` (free-text source: `name`, `widget`, `operator`, `filter_domain`, `domain`, `context`, `invisible`), `<filter>` (facet source: `name`, `domain`, `context`, `date`, `default_period`, `invisible`, `string`), `<group>`, `<separator>`, and `<searchpanel class=... view_types=...><field .../></searchpanel>`, producing `labels` (deferred label resolvers, e.g. many2one default autocomplete `display_name`), `preSearchItems`, `searchPanelInfo` (`{className, viewTypes, loaded, shouldReload}`), and `sections`. Defaults: label `All`, limit `200`, search-panel view types `['kanban', 'list']`. A search-panel section MUST follow `search_panel_section`: `id` (1-based), `type` (`category` for single select, `filter` for multi select), `fieldName`, `description`, `values` map, `enableCounters`, `expand`, `limit` (default 200), `icon`, `hierarchize` and `depth`, `domain`, `groupBy`, `activeValueId`; backend methods are `search_panel_select_range` for categories and `search_panel_select_multi_range` for filters; a mix of counters on categories and domains on filters disables all category counters with a warning.

**JWC-ARCH-009 — `arch_card`, QWeb hosts and directives.** A QWeb-template-host arch (e.g. `card`, `kanban`) MUST collect every node carrying `t-name` into `templateDocs` keyed by name; the template named `card` is mandatory and its absence is an error. Template nodes may contain `field`, `widget`, `button`, `t-call` and arbitrary markup. A form arch MUST compile as one `FormRenderer` template (not a named-template host) and may contribute an optional `buttonBox` sub-template. Template directives MUST obey the compiler's `OWL_DIRECTIVE_WHITELIST` (open set extended by compiler subclasses); unknown/forbidden directives MUST be warned about (`Forbidden directive ... used in arch`), not silently promoted.

**JWC-ARCH-010 — open custom arch contract.** The XML element set of no arch is closed by this contract: a new view type owns its arch elements and `archInfo` shape through its registered `ArchParser` (`parse(arch, relatedModels, resModel)`), and a client MUST call that registered parser rather than a fixed built-in parser. Unknown attrs/elements MUST be handled by the owning `ArchParser`; adding a view type MUST require no edit to this contract. `custom_view_id` in `view_description.views` identifies the specific loaded view row when applicable.

---

## 7. ORM, RPC, Session and Error Contracts

### 7.1 ORM/RPC requirements (OWS §7)

**WCR-ORM-001 — server error becomes `RPCError`.** A client RPC layer MUST construct an `RPCError` with `name` set to `RPC_ERROR` from a server response's `error` field, carrying `code`, `message`, `data`, `exceptionName`, and `subType`.

**WCR-ORM-002 — outcome broadcast on `rpcBus`.** A client RPC layer MUST broadcast an `RPC:RESPONSE` event on `rpcBus` for every request outcome, carrying either `result` or the constructed `error`.

**WCR-ORM-003 — network failure becomes `ConnectionLostError`.** A client RPC layer MUST construct a `ConnectionLostError` and reject the request promise when the network layer emits an error event.

**WCR-ORM-004 — `call_kw` URL construction.** A client ORM layer MUST construct backend method-call URLs as `/web/dataset/call_kw/<model>/<method>` when invoking `call(model, method, ...)`.

**WCR-EXT-001 — error handlers in ascending sequence.** A client error handling layer MUST register handlers in the `error_handlers` category with a `sequence`, and MUST evaluate them in ascending sequence order.

**WCR-EXT-002 — `defaultHandler` as fallback.** A client error handling layer MUST keep `defaultHandler` as the last-resort handler by assigning it the highest sequence among built-in handlers.

### 7.2 ORM and domain contracts (OWS §13.4)

**JWC-ORM-001 — `orm_crud_payload`.** Every CRUD call MUST be an `ORM.call(model, method, args, kwargs)` transported to `/web/dataset/call_kw/<model>/<method>`, with context merged from the user context and `kwargs.context`. The ORM methods MUST implement the Odoo contracts: `create(model, records)`, `read(model, ids, fields)` (empty ids short-circuit to `[]`), `write(model, ids, data)`, `unlink(model, ids)` (empty ids short-circuit to `true`), `webUnlink(model, ids)` (client-confirmed recovery for non-deletable records), `webSave(model, ids, data, spec)` (create on an empty recordset, else write; returns `websaved` dicts), `webSaveMulti(model, ids, data_list, spec)`, `webRead(model, ids, spec)` (nested relational fields via `spec.fields`), `webSearchRead(model, domain, kwargs)` → `{records, length}`, and `webReadGroup(model, domain, groupby, aggregates, kwargs)` → `{groups, length}`.

**JWC-ORM-002 — `relation_label`.** Relational display labels MUST use the Odoo `display_name` contract: `display_name` computed from `_rec_name` (fallback `'<model>,<id>'`), `name_create` → `(id, display_name)`, `name_search(name, domain, operator, limit=100)` → list of `(id, display_name)` pairs, and `web_read` for known ids. A client MUST NOT depend on a `name_get` method that does not exist in the Odoo 20.0 baseline.

**JWC-ORM-003 — `onchange_result`.** Onchange MUST be invoked as the model method `onchange(values, field_names, fields_spec)` (or `onchange_batch` for a batch of new records) through the ORM call surface and MUST handle the result shape `{value: map<field_name, value>, warning?: {title, message, type}}`: an empty dict means no field changed; `value` entries are web-read formatted values (x2many values are command lists applied to the caller's field); a warning (multiple warnings concatenated into one dialog) MUST be presented via the notification/dialog service. The first call with empty `field_names` returns defaults for every field in `fields_spec`. `domain` is not a return key of onchange in the registered baseline; field domains come from field metadata/dynamic expressions.

**JWC-ORM-004 — `access_query_result`.** Runtime capability queries MUST use `/web/dataset/call_kw/res.users/has_group` (`{model:'res.users', method:'has_group', args:[userId, group], kwargs:{context}}`) and `/web/dataset/call_kw/<model>/has_access` (`{model, method:'has_access', args:[ids, operation], kwargs:{context}}`), both disk-cached (by group xmlid / JSON of `[model, operation, ids]`). `has_group` MUST be pre-seeded from session flags (`isInternalUser` → `base.group_user`, `isSystem` → `base.group_system`, `isAdmin` → `base.group_erp_manager`, `isPublic` → `base.group_public`) plus every `session_info.groups` entry.

### 7.3 Session, version and error dispatch contracts

**JWC-DATA-001 — `session_info`.** The session payload (`/web/session/get_session_info`, produced by `ir.http.session_info()`) MUST carry `uid` (int or false for public), `is_system`, `is_admin`, `is_public`, `is_internal_user`, `user_context`, `db`, `server_version`, `name`, `username`, `partner_id` (int|null), `active_ids_limit` (default 20000), `max_file_upload_size`, `home_action_id`, `view_info` (`map<view_type, view_info>` authoritative view-type domain), `groups` (`map<group_xmlid, bool>`), `currencies`, `user_settings`, `bundle_params` (`{lang, debug?}`), and, only for internal users, `user_companies` (`{current_company, ...company hierarchy}`). The client MUST read capabilities from these fields and MUST NOT infer admin/system from `uid` alone.

**JWC-DATA-002 — `version_info_payload`.** `/web/webclient/version_info` and the version fields embedded in `session_info` MUST provide `server_version`, `server_version_info` (version tuple as a list; enterprise builds append trailing `'e'`), and `server_serie`. At startup the client MUST derive `odoo.info = {db, server_version, server_version_info, isEnterprise}` where `isEnterprise` is true iff the last `server_version_info` entry is `'e'`; documentation URLs MUST derive from `server_version_info` as in Odoo `urls.js`; the client SHOULD ping `/web/webclient/version_info` for offline reachability (`RPC:RESPONSE` updates offline status) and MUST poll the same endpoint after a home action to reload on server restart.

**JWC-DATA-003 — `error_dispatch_payload`.** Error handling MUST combine the `error_handlers` category (handlers with numeric `sequence`; built-ins use `rpcErrorHandler` 97, `requestEntityTooLarge` 99, `defaultHandler` 100, `swallowAllVisitor` 0; WCR-EXT-001/002), the `error_notifications` category keyed by `exceptionName` (notification descriptors `{title, message?, type?, sticky?, buttons?}`), and the `error_dialogs` category keyed by `exceptionName` or exception class (dialog component). Odoo exception-name titles MUST map to sticky warning notifications; `odoo.http.session.SessionExpiredException`/`werkzeug.exceptions.Forbidden` MUST map to a session-expired notification with reload; `504` MUST map to a request-timeout notification; dialogs MUST cover `AccessDenied`, `AccessError`, `MissingError`, `UserError`, `ValidationError`, `MissingActionError`, `ServerActionWithWarningsError` (WarningDialog), `RedirectWarning` (RedirectWarningDialog), `UnlinkBlockedError` (UnlinkBlockedErrorDialog), and session-expired/504 cases. Both categories are open sets for backend error names.

---

## 8. Current jodoo Implementation Conformance Register

The current jodoo web client is **not yet 100% Odoo-compatible**. The sections above are the target contract; this register records what is verified conforming and what must change. A passing jodoo test that asserts a divergent behaviour is not conformance evidence for this specification.

### 8.1 Verified conforming areas

| Requirement / contract | Evidence |
| :--- | :--- |
| `WCR-VIEW-001…005` (four prop validations, load in `willStart`, reload only on arch/type/resModel, `descr.props`, descriptor Controller + fixed `WithSearch`) | `addons/web/static/runtime/view.js:283-353`; `test/js/view-spec.test.js:15,33,69` |
| `WCR-ACTION-001…006` (last-request-wins, unknown type throws, six built-ins, uncommitted-changes guard, client action tag registry, extension handlers registry) | `addons/web/static/sdk/action.js:68-260`; `test/js/action-spec.test.js:18-157` |
| `WCR-MODULE-002`, `WCR-MODULE-005`, `WCR-MODULE-006` (deps-before-run, cycle reporting, define validation) | `addons/web/static/sdk/loader.js:36-47,103-121` |
| `WCR-REGISTRY-002`, `004`, `005`, `007`, `008` (default 50, ascending order, tie insertion order, stable category, `UPDATE` event) | `addons/web/static/sdk/registry.js:7-76`; `test/js/navbar-spec.test.js:24` |
| `WCR-PATCH-001…003` (invocation order, `_super`, string second arg rejected) | `addons/web/static/sdk/loader.js:284-345` |
| `WCR-ORM-003` (`ConnectionLostError` on network failure) | `addons/web/static/sdk/rpc.js:20-34,80-84` |
| `field_format_registry` 22 keys present | `addons/web/static/runtime/widgets.js`; `test/js/view-spec.test.js:139` |
| `JWC-COMP-003` (default field components by type in `field_components`, widget overrides by arch `widget` in `fields`, split `fields.js` / `widgets.js`, typed read/write, escaped QWeb templates) | `addons/web/static/runtime/fields.js`; `addons/web/static/runtime/widgets.js`; `test/js/runtime.test.js`; `test/js/composition.test.js` |
| `JWC-COMP-004` (template-file and slot/`t-call` composition subset: external templates under `static/src/xml/`, `data-slot` + `Component.add`, `t-call` partials, extensible template names) | views, field components and widgets conform for template files and slot/`t-call` composition; covered by `test/js/runtime.test.js` and `test/js/composition.test.js`; helper-fragment and parent-DOM tightening plus legacy components are recorded as gaps in §8.2 |

### 8.2 Non-conforming items (gaps to close)

| Area | Requirement / contract | Required Odoo behaviour | Current jodoo implementation | Status |
| :--- | :--- | :--- | :--- | :--- |
| Module loader | `WCR-MODULE-001` | Duplicate `define` is ignored | Throws `module already defined` (`addons/web/static/sdk/loader.js:46`) | Gap |
| Module loader | `WCR-MODULE-003/004/007` | Singleton re-init ignored; `module-started` event after store; four error classes `failed/missing/cycle/unloaded`; 4th `lazy` flag | No `module-started`, no error classes, `define` accepts 3 args only, no re-init guard (`loader.js:26-60`) | Gap |
| Registry | `WCR-REGISTRY-001/003/006` | Duplicate add throws `DuplicatedKeyError` unless `force`; `force` keeps prior sequence; missing `get` throws `KeyNotFoundError` | Overwrites and resets sequence/order; `get` returns `null` (`registry.js:16-29,50`) | Gap |
| Patch | `WCR-PATCH-004/005/006` | Prototype patches non-enumerable; unpatch restores originals and replays remaining patches; original descriptor recorded once | Patches defined `enumerable: true`; `unpatchAll` restores the captured descriptor without replaying other layers; descriptor captured per patch (`loader.js:284-345`) | Gap |
| Services | `WCR-SERVICE-001…005`, `WCR-ENV-001` | Layered async dependency-topological startup, `start(env,deps)`, `env.services`, UPDATE capture | Lazy `ServiceContainer` (`addons/web/static/sdk/shell.js:20-53`), factories in `app.js:31-43`; no `env.services` entry, no dependency layers, no start/UPDATE capture | Gap |
| Services plugin | `plugin_service_resource`, JWC-SERVICE-001/003 | `Resource<Plugin>` named `services`, `PluginManager`, `usePlugin`, `useService`, scoped plugins, legacy aliases, notification/dialog service contracts | No Plugin/Resource/PluginManager, no `useService`/`usePlugin`, no `registry.category('services')` aliases; `app.js` exposes custom `sdk.services` only | Gap |
| Bus | `event_bus_payload`, JWC-SERVICE-002 | One global `EventBus` with `GlobalBusPlugin` and `EnvBusBridgePlugin` (`env.bus`), `useBus` lifecycle | Per-instance `sdk.EventBus` (`addons/web/static/sdk/bus.js:6`); no global bus plugin, no `env.bus`, no `useBus` | Gap |
| RPC/ORM | `WCR-ORM-001/002/004`, `orm_crud_payload`, `relation_label`, `onchange_result`, `access_query_result` | `RPCError` (`RPC_ERROR`) with code/message/data/exceptionName/subType; `RPC:RESPONSE` on `rpcBus`; `/web/dataset/call_kw/<model>/<method>`; ORM `web_save/web_save_multi/web_read/web_search_read/web_read_group/web_unlink`; `display_name`/`name_create`/`name_search`; model `onchange`; `has_group`/`has_access` | `JodooError`/`JodooAccessError`/`JodooValidationError` (`rpc.js:5-40`), no `rpcBus`; call_kw is `POST /web/dataset/call_kw` with a body envelope (`rpc.js:113-125`, `app.js` dataset adapter); `name_get` used for labels (`orm.js:155-190`); onchange is `/web/dataset/onchange` (`WebClientProtocol.java:685-806`); no `has_group`/`has_access` runtime queries | Gap |
| Error dispatch | `WCR-EXT-001/002`, `error_dispatch_payload` | Sequenced error handlers with `defaultHandler` 100; `error_notifications` and `error_dialogs` open registries; Odoo exception mappings | `error_handlers` category exists but no sequenced dispatcher/defaultHandler (`registry.js`, `runtime/registry.js:50`); no error notification/dialog categories | Gap |
| Action data | `action_act_window`, `action_views_ordering`, `action_type_union` | Full act_window field set; open action type union via handlers; explicit `view_mode` constraints | `ActionService.descriptor` emits subset (`ActionService.java:66-100`); closed `ACTION_MODELS` allowlist (`IrDefs.java:42`) rejects extension models; `view_mode` duplicate/space validation not verified | Gap |
| Action data | `action_load_result`, `action_run_result`, `action_breadcrumbs_result`, `action_context_keys`, `call_button_result` | Odoo `/web/action/load` cleaned descriptor or `False`; run result dict/False with client falsy→`act_window_close`; breadcrumbs rules; context key filter; `/web/dataset/call_button/<model>/<method>` | Load adds `executable: true` and `close: true` (not in Odoo shape) and omits full clean_action normalization (`WebClientProtocol.java:296-355`); run returns `{result, generation}` envelope (`:565-596`); breadcrumbs exists (`:367-492`, rule parity unverified); no `call_button` route; context filter implemented (`action.js:43-59`) | Gap |
| View types | `view_type_domain`, JWC-VIEW-001/010 | `session.view_info` from `ir.ui.view` selection + `_get_view_info()`; views registry is canonical `views`; lazy bundle re-resolution | `view_info` built from static `IrDefs.VIEW_TYPES` (`WebClientProtocol.java:203-222`); runtime view descriptions use category `runtime.views`, not canonical `views` (`runtime/registry.js:45`); no lazy bundle load | Gap |
| View data | `get_views_result`, `view_descriptor`, `get_views_options`, `view_description`, `custom_arch` | OWS view/data shapes, option flags, `custom_view_id`, descriptor `ArchParser`/`Compiler`/`Model`/`Renderer` hook and open `archInfo` | `/web/dataset/load_views` returns custom envelope with `filters`/`groupby` defaults (`WebClientProtocol.java:807-848`); descriptors add `name/model/priority/mode/ir/xmlid/models` and vary `models` shape (`ViewService.java:109-151`); options flags not accepted; descriptions never invoke `descr.ArchParser`/`Compiler`; arch parsed by fixed `ArchCompiler` (`view.js:204-226`) | Gap |
| Field metadata | `field_metadata`, JWC-VIEW-005 | Full Odoo attribute family (help, relation_field, model_field, trim, size, min_display_digits, domain, context, groups, definition_record*, aggregator, change_default, falsy_value_label, group_expand, …) | `ModelIntrospector.fieldsGet` emits a reduced/different set (`name,type,string,translate,required,readonly,compute,store,searchable,sortable,groupable,comodel,relation,depends,ondelete,proxy,related,default,digits,precision,currency_field,inverse,selection`) | Gap |
| Embedded views | `embedded_view_spec`, `subview_flags` | Embedded x2many subview parsing and `useSubView` behavior | No embedded subview parser/model; relation widgets render HTML lists without subview views | Gap |
| Search model | `search_view_result`, `search_item`, `ir_filter_record`, `search_query_state`, `search_panel_section`, `search_menu_types` | Odoo search model data contracts and `ir.filters` favorites, search panel sections | `SearchManager` uses custom state and localStorage favorites (`sdk/search.js:53-316`); no `ir.filters`, search panel, or query-state contract | Gap |
| Arch inheritance | JWC-ARCH-001/002/003 | Odoo `ir.ui.view` combination order, xpath five positions, groups postprocess, translation | jodoo applies its own depth→priority→name→id ordering and translation/group filters (`ViewService.java:66-260`); parity with Odoo combination ordering not verified | Partial / Gap |
| Arch expressions | `arch_field_expression`, JWC-ARCH-004 | Full Python expression semantics in views/domains/modifiers | Custom `sdk/expr.js` / `domain.js` subset; not a Python-semantics evaluator | Gap |
| Arch grammars | `arch_form`, `arch_list`, `arch_graph`, `arch_pivot`, `arch_calendar`, `arch_search`, `arch_card`, `qweb_directive_set`, `arch_form_template`, `compiled_template` | Per-view arch parser outputs and OWL/QWeb template compilation with open directive whitelist | `ArchCompiler` emits fixed shapes (`layout`, `searchSpec`, `buttons`, `fields`; `sdk/arch.js:83-216`); no Odoo `ArchParser` outputs, no QWeb/OWL compiler (islands support only `<t t-name>` + `t-esc`, `runtime/index.js:77-103`) | Gap |
| Menu | `menu_payload`, JWC-MENU-001/002/003 | `web_menus` map with `appID/actionID/actionModel/actionPath/webIcon/webIconData/webIconDataMimetype/backgroundImage`; `/web/webclient/load_menus`; IndexedDB cache keyed `{debug}`; `selectMenu`/`setCurrentMenu` semantics | `/web/bootstrap` and `/web/apps` return `{root:"root", menus:{...}}` with `app_id/action_model/action_id/web_icon/web_icon_data` (`MenuService.java:52-108`, `WebApp.java:469-518`); `/web/webclient/load_menus` absent; no IndexedDB cache; app action lifted client-side (`runtime/menu.js:6-110`) | Gap |
| Session/version | `session_info`, `version_info_payload`, JWC-DATA-001/002 | `/web/session/get_session_info` full shape; `/web/webclient/version_info`; `odoo.info`/`isEnterprise`; reachability + home reload | `/web/session` returns small payload `{uid, generation, version, db, models, activeApp, user, company, name, login, company_id, user_context, view_info}` (`WebClientProtocol.java:162-201`); missing `is_system/is_admin/is_public/is_internal_user/server_version/partner_id/active_ids_limit/max_file_upload_size/home_action_id/groups/currencies/user_settings/bundle_params/user_companies`; no version_info endpoint or `odoo.info` | Gap |
| Component substrate | `runtime_substrate`, JWC-COMP-001/002 | OWL `Component` contract identity, reactivity/lifecycle hooks, QWeb compiler; patchable addressable classes | Custom string-HTML `Component` (`runtime/component.js:16-199`) with `onMounted`/`onWillUnmount`/`setState`/`effect` but no OWL `Component` symbol, no QWeb compiler, no `useEffect`/`useSubEnv`-compatible hooks; module names are `web.*` not Odoo module paths | Gap |
| Component composition and templates | JWC-COMP-004 | Every component composed from lower-level components and rendered from template files; JS helper fragments limited to leaf inline content; parent never clears or replaces mounted child DOM | Views, field components, widgets, `UserMenu`, `Cog`, `AppsGrid`, `TabBar` and `ViewSwitcher` use template files and slots (`web_views.xml`; `test/js/navbar-spec.test.js`, `test/js/composition.test.js`); `ControlPanel`, `SearchView`, `ListView`, `KanbanView`, `GraphView` and `MapView` still delegate body fragments to `*Html()` helpers; `runtime/action-container.js:25-57,93,248-272` writes `hosts.content.innerHTML` and mounts views imperatively; `runtime/shell.js` (`ShellOutlet`), `runtime/chrome.js` (`MenuNav`) and `addons/mail/static/src/js/mail_components.js:704,979,1320` still render JS-built HTML. `Component.patchHtml` and `syncChildren` now reconcile added/removed `[data-slot]` hosts and `[data-region]` blocks (`addons/web/static/runtime/component.js:243-368`; `test/js/composition.test.js`) | Gap |
| Component props lifecycle | JWC-COMP-005 | Parent props changes delivered through `onWillUpdateProps` before re-render; child props read-only, no in-place mutation | `Component.updateProps`/`onWillUpdateProps` exists (`addons/web/static/runtime/component.js:77-96`) and `FieldComponent.updateProps` (`addons/web/static/runtime/fields.js:156`) notifies the hook before re-render (`test/js/composition.test.js`); `View.updateProps` copies into `withSearch.props` (`runtime/view.js:333`) and `ControlPanel.update` mutates `props` in place (`runtime/control-panel.js:29-33`) | Partial |
| Component error containment | JWC-COMP-006 | Component render/lifecycle/effect/handler errors reported and contained through an error hook or boundary | Base `Component` reports failures with component/template identity and contains render/mount/effect/event/props/unmount errors through `onError` with an escaped default fallback and recoverable `lastError` (`addons/web/static/runtime/component.js:99-147,298-384`; `test/js/composition.test.js`); component subclasses outside `Component` are not audited | Partial |
| Shell/layout | `shell_surface`, `extension_mount`, JWC-LAYOUT-001/003 | Replaceable shell around preserved substrate; dialogs/notifications via Odoo services; append+modify mounts on actual classes | Shell implemented via jodoo-specific `chrome.*` surfaces and `ShellOutlet` (`runtime/shell.js:8-320`); no notification/dialog service keys on `registry.category('services')`; `window.jodooComponents.register` is a jodoo-only extension path (`app.js`) | Gap |
| Responsive layout | JWC-LAYOUT-004 | Reflow across compact/medium/wide viewports without document overflow; single-column form on compact; actions operable without hover; collapsible navigation; viewport-safe popovers | Single `@media (max-width:900px)` block (`addons/web/static/app.css:431-439`); no `matchMedia`/`ResizeObserver`/pointer handling in client JS; row actions hidden until hover (`app.css:238-239`); fixed two-column form grid (`app.css:319`), 220 px search input (`app.css:163`), non-wrapping navigation (`app.css:99`); `o_client_fullscreen` hides all chrome (`app.css:429`) | Gap |
| Reactivity — state and derived values | JWC-REACT-001 | Key-level dependency tracking; cached derived values; effect-driven rendering; automatic disposal | Reactive core tracks property keys (`addons/web/static/sdk/reactive.js`) and `useState`/`useComputed` exist (`addons/web/static/runtime/component.js`; `test/js/runtime.test.js`), but runtime components still call render manually (about 29 `this.render()` calls in `runtime/*.js`) and `Store` tracks top-level keys only (`runtime/store.js:9-78`) | Gap |
| Reactivity — scheduling and diagnostics | JWC-REACT-002 | Batched microtask flush; once-per-flush effects; diagnostic on cycle or cap; errors routed to boundary | Microtask batching and diagnostics are implemented: `Reactive.setErrorHandler` reports effect errors, effect-cycle caps (`MAX_RUNS = 100`) and unsettled flushes (`MAX_FLUSH_ROUNDS = 16`) instead of dropping work silently (`addons/web/static/sdk/reactive.js:17-40,64-104`; `test/js/orm.test.js`); component-side failures route to `onError` (`runtime/component.js`) | Partial |
| Reactivity — keyed patching | JWC-REACT-003 | Keyed `t-foreach` and slot reuse preserving focus, state and scroll; minimal DOM patches | `patchHtml` still compares `innerHTML`, replaces region or container content and preserves only slot hosts (`runtime/component.js:243-293`); keyed `t-key` matching and item-level reuse are absent, and islands regex-replace `innerHTML` (`runtime/index.js:85-95`) | Gap |
| Reactivity — record and label invalidation | JWC-REACT-004 | Per-field record tracking; write/silent-write/`discard` invalidation; label caches invalidated on change | `RecordProxy` tracks and triggers per-field keys (`addons/web/static/sdk/orm.js:84,107,117,131`); `DisplayNames` label keys are reactive and invalidated on `set`/`setSilent`/`discard`, `clear`, `invalidate` and `load` (`sdk/orm.js:13-61,105-133,211-283`; `test/js/orm.test.js`); registry/template-change invalidation is not implemented | Partial |

> The architecture baseline clauses `JWC-COMP-004…006`, `JWC-LAYOUT-004`, and `JWC-REACT-001…004` are normative in §2. Implementation gap closure for architecture-quality items that are not OWS identity/data-contract gaps (responsive layout and touch, shell/chrome/action-container/mail template migration, effect-driven reactivity and keyed DOM patching) is tracked as **R52** in `docs/ROADMAP.md` §7. R52 uses the `JWC-*`, `WCR-*` and `JWC-ORM-*` contracts in this register as its compatibility boundary and does not change the status of any OWS gap row above.

### 8.3 Verification baseline

Existing suites (`./run-tests.sh`, `./run-js-tests.sh`) pass for the current jodoo behaviour (1076 Java / 186 JavaScript at the last run). They do not demonstrate Odoo conformance for any gap row above. Conformance work must be driven by Odoo-contract tests (OWS requirement IDs and the §13 data contracts) that fail until the gap is closed.

---

## 9. Requirement Index

### 9.1 OWS requirements (45)

| Section | IDs | Status in current jodoo |
| :--- | :--- | :--- |
| Module | `WCR-MODULE-001…007` | Partial: `002/005/006` conforming; `001/003/004/007` gap |
| Registry | `WCR-REGISTRY-001…008` | Partial: `002/004/005/007/008` conforming; `001/003/006` gap |
| Patch | `WCR-PATCH-001…006` | Partial: `001/002/003` conforming; `004/005/006` gap |
| Service / Environment | `WCR-SERVICE-001…005`, `WCR-ENV-001` | Gap |
| Action | `WCR-ACTION-001…006` | Conforming per `test/js/action-spec.test.js` |
| View | `WCR-VIEW-001…006` | Conforming per `test/js/view-spec.test.js` (module-namespace addressing of §5.1/8.2 still a gap) |
| ORM / Extensions | `WCR-ORM-001…004`, `WCR-EXT-001…002` | Partial: `WCR-ORM-003` conforming; `001/002/004` and `EXT-001/002` gap |

### 9.2 JWC requirements and data contracts

| Area | IDs / OWS contract | Status in current jodoo |
| :--- | :--- | :--- |
| Services, plugins, bus | `JWC-SERVICE-001…003` (`plugin_service_resource`, `event_bus_payload`, `user_feedback_payload`) | Gap |
| Components, composition and shell | `JWC-COMP-001…006`, `JWC-SHELL-001…003`, `JWC-LAYOUT-001…004` (`runtime_substrate`, `qweb_directive_set`, `shell_surface`, `extension_mount`, responsive layout) | Partial: `JWC-COMP-003` conforming; `JWC-COMP-004` partial (slot/region patch reconciliation and `UserMenu`/`Cog`/`AppsGrid`/`TabBar`/`ViewSwitcher` template migration tested; helper-fragment, parent-DOM and remaining legacy components gap); `JWC-COMP-005/006` partial (base `Component` update hook and error boundary implemented); `JWC-COMP-001/002`, `JWC-SHELL-*` and `JWC-LAYOUT-*` gap |
| Reactivity | `JWC-REACT-001…004` (fine-grained state and derived values, batched scheduling and diagnostics, keyed reconciliation, record and label invalidation) | Partial: reactive core, `RecordProxy` field keys, microtask batching, cycle/flush diagnostics and `DisplayNames` label invalidation implemented and tested; `useState`/`useComputed` not yet adopted across runtime components, keyed reconciliation and registry/template cache invalidation absent |
| Menu | `JWC-MENU-001…005` (`menu_payload`) | Gap |
| Action data | `JWC-ACTION-001…009` (`action_act_window`, `action_views_ordering`, `action_type_union`, `action_load_result`, `action_run_result`, `action_breadcrumbs_result`, `action_context_keys`, `call_button_result`) | Partial: `JWC-ACTION-007` context filter implemented; rest gap/partial |
| View data | `JWC-VIEW-001…010` (`view_type_domain`, `custom_arch`, `get_views_result`, `view_descriptor`, `get_views_options`, `view_description`, `field_metadata`, `field_format_registry`, `embedded_view_spec`, `search_view_result`, `view_type_family`) | Partial: formatter keys present and `view_description` alias normalization present (`runtime/view.js:258-282`); rest gap |
| View arch | `JWC-ARCH-001…010` (`arch_field_expression`, `arch_form`, `arch_list`, `arch_graph`, `arch_pivot`, `arch_calendar`, `arch_search`, `arch_card`, `compiled_template`, `arch_form_template`, `qweb_template_host`, `search_panel_section`, `ir_filter_record`) | Partial: five xpath positions, groups postprocess, translation, modifiers present; full Odoo grammar/expression/QWeb parity gap |
| ORM/RPC/session/errors | `JWC-ORM-001…004`, `JWC-DATA-001…003` (`orm_crud_payload`, `relation_label`, `onchange_result`, `access_query_result`, `session_info`, `version_info_payload`, `error_dispatch_payload`) | Gap |
