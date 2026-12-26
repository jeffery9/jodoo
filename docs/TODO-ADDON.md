# External Addons and the Todo Module

`addons/` at the repository root holds Odoo-style business addons that follow the
Odoo addon physical layout with compiled Java in place of Python modules. They
are discovered from the classpath, installed through `ModuleManager`, and
contribute Java-defined models, fields, method layers and HTTP controller routes,
XML initialization data, browser assets, and JavaScript client components.
`addons/todo` is the reference implementation: a personal task board with
projects, task states, priorities, a `js_class` kanban renderer over the standard
webclient view stack, controller
endpoints, and model methods authored entirely in Java inside the addon package.

## 1. Odoo Physical Layout

```
addons/
└── todo/
    ├── manifest.toml                     # Odoo-style __manifest__.py equivalent
    ├── README.rst                        # Package layout and installation notes
    ├── DESCRIPTION.rst                   # Application description
    ├── icons/icon.png                    # Application icon
    ├── models/
    │   └── TodoModels.java               # Models, fields and method layers
    ├── controllers/
    │   └── TodoControllers.java          # HTTP controller routes
    ├── actions/
    │   └── TodoServerActions.java        # Compiled ir.actions.server handlers
    ├── views/
    │   └── todo_views.xml                # Views, actions and menus
    ├── data/
    │   ├── todo_server_actions.xml       # ir.actions.server records
    │   └── todo_demo.xml                 # Demo records (not auto-loaded)
    ├── security/
    │   ├── ir.model.access.csv           # Model access declarations
    │   └── todo_security.xml             # Record rule declarations
    ├── i18n/
    │   └── todo.pot                      # Translation template
    └── static/
        ├── description/index.html        # Customer-facing description page
        └── src/
            ├── css/todo_board.css        # Kanban card badge stylesheet
            └── js/todo_board.js          # todo_board js_class kanban renderer
```

Every standard Odoo addon directory has a concrete counterpart: `models/` and
`controllers/` hold compiled Java classes instead of Python modules, `views/`
holds views/actions/menus, `data/` holds initialization or demo records,
`security/` holds the Odoo-standard access CSV and rule XML, `i18n/` holds
gettext catalogs, `icons/` holds the application icon, and
`static/description/index.html` is the customer-facing description page.
No `.py` file is introduced: the runtime is pure JDK 17.

`AddonPackage` (`jodoo.core.module`) discovers addon directories under
`/addons/` on the classpath (with `/addons/index.txt` as a packaged-classpath
fallback), reads `manifest.toml`, parses `security/ir.model.access.csv` and
`i18n/`, and constructs a `ModuleManifest`. `AddonPackage.registerAll(modules)`
discovers every addon under `addons/`, including the `web` addon, without
resolving their compiled `AddonCode` classes: `manifest.toml`'s `code` key is
recorded as `ModuleManifest.codeClasses`, and the classes are instantiated
lazily by `ModuleManager.hooksFor` / `defsFor` / `ownedModels` only when the
addon is enabled, upgraded or uninstalled. At host startup
`AddonPackage.registerAll` registers all discovered addons, then
`ModuleManager.restore(store)` restores persisted `ir.module.module` states and
installs `auto_install` modules only on a fresh store or when not explicitly
disabled.

`manifest.toml` uses a flat TOML subset (string, boolean, and string-list
values): `name`, `version`, `summary`, `short_desc`, `description`, `author`,
`license`, `category`, `application`, `installable`, `sequence`, `auto_install`,
`depends`, `excludes`, `models`, `data`, `demo`, `controllers`, `code`,
`[assets]`, and `icon`. The `[assets]` table maps a bundle name to an ordered
path list; `todo` declares `installable`,
`sequence`, `data`, `demo`, `code`, `"web.assets_backend"`, and `icon`;
`models` and `controllers` are optional compatibility keys for addons
that choose declarative JSON contributions. `todo` sets `auto_install = true`
so a fresh server starts with the board available; remove the flag for on-demand
installation from the Applications launcher.

`ModuleManager` mirrors Odoo's lifecycle semantics: `installable = false`
rejects installation and projects `state = uninstallable` into
`ir.module.module`; `sequence` orders independent modules before dependent
ones; `excludes` blocks installation alongside conflicting installed modules;
`demo` rows stay separate from installation data and load on demand through
`installDemo`; `<odoo noupdate="1">` and `<record noupdate="1">` protect rows
from upgrade overwrite; module-owned model rows are removed on uninstall; and
compiled `AddonCode` classes inherit `ModuleHook` (`preInit`, `postInit`,
`uninstall`) as the Java equivalent of Odoo's init/uninstall hooks, with no
Python execution. `ir.module.module` projects `sequence` and `icon`, while
`/web/apps` exposes the real icon URL, author, license and version.

## 2. Java-Defined Models and Typed XML Data

`TodoModels.models()` returns `AddonCode.ModelSpec` entries that declare
`todo.project` and `todo.task` with typed `FieldDef` instances and `rec_name`.
`ModuleManager.defsFor` publishes them as `ModelDef` contributions attributed to
the `todo` module in the same generation as the addon's method layers, with no
JSON model file, Python interpreter, or generated Java model class involved.

`views/todo_views.xml` uses Odoo `<record id="..." model="..."><field ...>`
syntax. Two additions make Odoo-style data files work with jodoo's typed fields:

- `<field name="..." ref="todo.action_todo_board"/>` or `ref=".menu_todo"`
  produces a `ModuleManifest.XmlRef`; `ModuleManager.resolveValues` resolves it
  to `model,id` for `REFERENCE` fields or to an integer id for relational
  fields (`MANY2ONE`/`ONE2MANY`/`MANY2MANY`), throwing on unresolved xmlids.
- XML text values are coerced to the target `FieldDef`'s `INTEGER`, `FLOAT`,
  `BOOLEAN`, or `MANY2ONE` type before `Env.create`/`Env.write` validation.

The views file registers six primary views, three `ir.actions.act_window` actions
(including `todo.action_todo_board` with `view_mode="kanban,list,form"`), and four
menus chained by `parent_id` and `action` references. Each row receives a
`todo.<xmlid>` external identifier. `data/todo_demo.xml` holds three sample
records with xmlid references; it is declared under `demo` rather than `data`,
so a standard installation does not load demo records, while
`AddonPackage.parseXmlData` can parse and validate it directly.

## 3. Model Method Layers

`TodoModels.methods()` returns `AddonCode.MethodSpec` entries; each binds a Java
`jodoo.core.meta.Method` body to a model and is appended as an outermost
`ModelDef.extendFor` layer attributed to `todo`, so it is callable through
`Env.invoke`, JSON-RPC `call_kw`, `/web/dataset/call_kw`, controller routes, and
`Call.invokeSuper`. The framework still supports declarative `AddonMethod`
layers in `models/*.json` for backward compatibility, but `todo` uses Java for
every method.

`todo.task` implements:

- CRUD overrides `create`, `write`, `unlink` and `search_read` (§7).
- State transitions `action_start`, `action_done`, `action_cancel`,
  `action_reset`, plus view buttons `action_mark_high` and `action_archive`.
  `action_done` rejects completing a cancelled task before writing `done`.
- `action_toggle_star`, which reads each record's current `is_starred` flag and
  writes its negation independently.
- `action_set_priority(priority)`, which validates the argument and writes it.
- `board_summary`, which groups active tasks by `state` through `read_group`.
- `action_postpone(days)` and `action_escalate_overdue()` (§4).

`todo.project` implements `action_archive_tasks`, which searches `todo.task`
with `[["project_id", "in", ids]]` and writes `active=false` to the matches.

## 4. Java Business Logic

An addon ships real Java code under `models/`, `controllers/` and `actions/`
and declares its entry classes in `manifest.toml`:

```toml
code = ["jodoo.addons.todo.models.TodoModels",
        "jodoo.addons.todo.controllers.TodoControllers",
        "jodoo.addons.todo.actions.TodoServerActions"]
```

Each class implements `jodoo.core.module.AddonCode` and exposes a public
no-argument constructor. `AddonPackage` loads the compiled class from the
classpath (cached per class name), verifies that `addon()` matches the manifest
name, and contributes four faces:

- `models()` — `List<AddonCode.ModelSpec(name, recName, fields)>` model
  definitions published through `ModuleManager.defsFor`.
- `methods()` — `List<AddonCode.MethodSpec(model, name, body)>` named Java
  method layers appended as `ModelDef.extendFor` contributions at the end of
  the installing addon's definitions, giving them the outermost layer in the
  composed method chain. A Java layer can delegate with
  `Call.invokeSuper(args)`; the layer's module tag is the addon name.
- `controllers()` — `List<AddonController>` built with
  `AddonController.code(...)` and a Java `Handler`, registered in declaration
  order.
- `serverActions()` — `List<ServerActionSpec(name, handler)>` compiled Java
  handlers for `ir.actions.server` rows, published in `Registry.serverActions`
  for the installed generation and withdrawn on uninstall.

Handlers receive `(Env env, AddonController.Request request)`, where `Request`
carries `addon`, `route`, `httpMethod`, `path`, `query`, `body`, and `uid`.
`auth='none'` passes a null `Env` (pure-code endpoints), `auth='public'` a
superuser `Env`, and `auth='user'` an `Env` pinned to the caller's uid. All
ORM operations inside methods and handlers go through `Env`, preserving
generation pinning and three-layer access control; `AccessError` maps to `403`.

`TodoModels.java` demonstrates:

- Overriding `todo.task.create`, `write`, `unlink` and `search_read` in Java to
  trim task names, protect starred tasks from deletion and apply a default
  `sequence, id` ordering, delegating to the base ORM layer via
  `Call.vals()` / `Call.superWith(vals)` / `Call.invokeSuper` and using the
  Odoo-style `self` facade (`Call.write`, `Call.read`, `Call.create`,
  `Call.unlink`) for recordset actions (§7).
- `todo.task.action_postpone(days)` — validates a 1..365 day count, computes a
  new `due_date` with `java.time.LocalDate` from the current date or today, and
  writes through `Env`.
- `todo.task.action_escalate_overdue()` — builds a prefix domain for active
  overdue non-high tasks with `searchRead` and raises their priority to `high`.

No source compilation, class generation, Python interpreter, or third-party
scripting engine happens at runtime: addon Java sources are compiled by the
build alongside the core, and installation only wires the already-compiled
classes into the Registry and router. Uninstalling the addon removes its model
definitions, method layers, server action handlers and routes on the next
Registry generation.

`TodoServerActions.serverActions()` exports `todo.archive_done`, a
`ServerActionHandler` that archives active `todo.task` records already in the
`done` state and returns the archived count. `data/todo_server_actions.xml`
declares four bound `ir.actions.server` records on `todo.model_todo_task`:
`server_action_archive_done` (`state=code`, `code=todo.archive_done`),
`server_action_archive_done_code` (`state=code`, inline `for`/`if` code block that
archives done tasks and returns the active count),
`server_action_mark_high` (`state=object`, `method=action_mark_high`), and
`server_action_escalate_overdue` (`state=object`,
`method=action_escalate_overdue`). Executing any of them via
`/web/action/run`, JSON-RPC `ir.actions.server.run`, or `ServerActionService`
uses the caller's `Env`, so ACLs and record rules apply to the business code.

## 5. Controller Endpoints

All `todo` HTTP endpoints are implemented in `TodoControllers.controllers()`
using `AddonController.code`, equivalent to `@http.route` on an Odoo
`http.Controller`. `AddonPackage.controllers` returns them in declaration
order, and `AddonRouter` matches them against installed addons in module install
order. Uninstalling an addon immediately withdraws its routes. The framework
retains `AddonController.fromMap` and `controllers/*.json` parsing for
declarative addons, though the `todo` addon does not use them.

- Route templates support Odoo `<int:name>` / `<name>` and `{name}` segments;
  integer segments are parsed into `Integer` path parameters exposed through
  `request.path()`.
- `auth`: `none` (no `Env`), `public` (superuser `Env`), or `user` (requires an
  explicit positive `uid` from query or JSON body, otherwise `400`).
- `type`: `json` wraps the result with `generation`, `route`, and `addon`;
  `http` returns a string result directly with `content_type` (default
  `text/html; charset=utf-8`).

`todo` exposes eleven Java handlers:

| Route | Auth | Type | Behavior |
| :--- | :--- | :--- | :--- |
| `/todo/ping` | `none` | `json` | Returns `{"status":"ok","addon":"todo"}` |
| `/todo/board/banner` | `none` | `http` | Returns `todo board ready` as `text/plain` |
| `/todo/board/summary` | `public` | `json` | Invokes `board_summary` |
| `/todo/task/<int:id>/start` | `user` | `json` | Invokes `action_start` |
| `/todo/task/<int:id>/reset` | `user` | `json` | Invokes `action_reset` |
| `/todo/task/<int:id>/done` | `user` | `json` | Invokes `action_done` |
| `/todo/task/<int:id>/star` | `user` | `json` | Invokes `action_toggle_star` |
| `/todo/task/<int:id>/priority` | `user` | `json` | Invokes `action_set_priority` with `body.priority` |
| `/todo/code/info` | `none` | `json` | Returns `{"addon":"todo","engine":"java"}` |
| `/todo/task/<int:id>/postpone` | `user` | `json` | Invokes `action_postpone` with `days` from body or query |
| `/todo/task/escalate_overdue` | `user` | `json` | Invokes `action_escalate_overdue` |

`RpcServer.start` and `JodooServer` register a root context so these endpoints
are served on the same port as `/web`, `/jsonrpc`, and `/admin`.

## 6. Browser Assets, Icon and Description Page

`WebApp` adds an `assets` array to the `/web/bootstrap` response via
`AddonPackage.assetsForInstalled(modules)`, listing declared CSS and JS assets
of installed addons in module install order. Assets are served from
`/web/addons/<addon>/<path>` only when the addon is installed and the path is
under `static/` or equals `icons/icon.png`; `AddonPackage` rejects path
traversal and absolute paths, and `WebApp` returns 404 for uninstalled addons or
missing files. Binary assets are read as raw bytes through
`AddonPackage.bytes` and written without UTF-8 decoding, so the PNG icon is
served intact with `image/png`.

`static/description/index.html` is the customer-facing description page in the
Odoo App Store tradition: business language, bilingual headings and card layout,
with no internal implementation terms. It is served from the package directory
like any other `static/` file, but is not injected into the webclient shell.

`static/app.js` exposes two global contracts:

- `window.jodooComponents.register(tag, component)` / `.get(tag)` — registers a
  client component keyed by the `ir.actions.client` `tag`.
- `window.jodoo` — controlled API surface (`escapeHtml`, `notify`, `api`,
  `post`, `rpc`, `dataset`, `controller`, `openForm`, `refreshRecords`,
  `renderActiveView`, `state`). `controller(method, path, body)` calls an addon
  controller route with the caller's uid and returns its `result`.

On boot, `app.js` loads all `bootstrap.assets` stylesheets and scripts
sequentially before rendering the shell, so addon components are registered
before any user action. `openAction` dispatches `ir.actions.client` to the
registered component's `mount(container, action, jodoo)` inside a tab, and tab
switching re-invokes the active tab's renderer. Selecting an application card
whose root menu has no action opens its first actionable child menu.

`addons/todo/static/src/js/todo_board.js` does not define a page. It registers an
Odoo-style `js_class` view description (`todo_board`) whose Controller extends the
generic `runtime.KanbanView`, and overrides only `cardDecoration` to add priority,
due-date and project badges. The webclient view stack owns the page:

- `todo.action_todo_board` is an `ir.actions.act_window` with
  `view_mode="kanban,list,form"`, so the board opens the `ir.ui.view` kanban arch
  through `ViewBuilder` / `View` / `WithSearch`, with the standard control panel,
  search view, pager and view switcher.
- `view_task_kanban` declares `js_class="todo_board"` and `default_group_by="state"`.
  Columns, their order and their labels come from the server's `fields_get`
  selection metadata, so every declared state renders even when empty; no column,
  priority or state list is hardcoded in JavaScript.
- Card fields and the `Star` / `Start` / `Complete` / `Reopen` buttons come from the
  arch. Buttons dispatch through `ViewComponent.invokeObjectButton` and
  `/web/dataset/call_kw`, reaching the same Java model methods as the former
  controller endpoints.
- Create and edit use the standard form view; search, filters and group-by use the
  standard search view. All reads and writes pass through the caller's `Env`, so
  model, field and record access control applies identically to every other view.
  All dynamic strings pass through `escapeHtml`.

`static/src/css/todo_board.css` only styles the card badges (`.o_todo_badges`,
`.o_todo_badge`) using local CSS custom properties with fallbacks and system fonts;
no external URL or third-party library appears in any addon asset.

## 7. CRUD Overrides and View Object Buttons

An addon can override standard CRUD methods as Java layers on the ordered model
method chain. `CrudMethods` (`jodoo.core`) supplies the implicit bottom ORM
layer for `create`, `write`, `unlink`, `read`, `search`, `search_count`,
`search_read`, `read_group`, `name_get` and `name_search`, with canonical
signatures (`create(vals)`, `write(ids, vals)`, `unlink(ids)`,
`read(ids, fields)`, `search(domain, kw)`, `search_count(domain, kw)`,
`search_read(domain, fields, kw)`, `read_group(groupby, aggregates, domain, kw)`,
`name_get(ids)`, `name_search(needle, domain, limit)`). The final argument of
query methods is always a keyword map carrying `order`, `offset`, `limit`,
`active_test`, `domain`, `fields`, `groupby` or `aggregates`.

`/web/dataset/*` and `/jsonrpc` enter the method chain only when the composed
model declares a layer for the invoked CRUD method; otherwise they keep direct
`Env` dispatch. `Env.invoke` leaves CRUD permission checks to the base ORM
layer, so overrides inherit model, field and record access rules without an
extra read check. An override can preprocess arguments and delegate through
`Call.invokeSuper(args)`, or replace the operation entirely.

`TodoModels.java` declares four such layers on `todo.task`:

- `create(vals)` trims `name` and rejects blank names before delegating.
- `write(ids, vals)` trims `name` when present and rejects blank updates.
- `unlink(ids)` refuses to delete starred tasks (`is_starred=true`) before
  delegating to the cascade-aware `Env.unlink`.
- `search_read(domain, fields, kw)` adds `order="sequence, id"` only when the
  caller did not supply an explicit order, then delegates.

`views/todo_views.xml` binds Java model methods with Odoo-style
`<button type="object" name="..." string="..." class="..."/>` inside form, list
and kanban archs. `static/app.js` parses the arch returned by
`/web/dataset/load_views`, extracts `<button type="object">` nodes with a
`/^[a-z][a-z0-9_]*$/` method name, renders them in the form modal actions or
on list rows and kanban cards, and calls `/web/dataset/call_kw` with the
selected record ids on click. `action_mark_high` and `action_archive` are
implemented in `TodoModels.java` for form/list buttons; kanban buttons call
`action_toggle_star` and `action_done`, and the project form calls
`action_archive_tasks`.

Object buttons are the only arch elements interpreted by the browser shell:
there is no `type="action"` / `type="url"` button handling, modifier
evaluation, or QWeb interpreter. Uninstalling the addon withdraws its CRUD
layers, view data and buttons in one atomic `Registry` generation.

## 8. Security, Translations and Build

`AddonPackage.accessCsv(addon)` parses the Odoo-standard nine-column
`security/ir.model.access.csv` (stripping a UTF-8 BOM when present) into
`AccessRow` records with `id`, `name`, `modelRef`, `groupRef`, and four boolean
permission flags. `AddonPackage.translations(addon)` discovers catalog files
under `i18n/` in deterministic order. `security/todo_security.xml` follows the
Odoo `<record model="ir.rule">` format with `<field name="domain_force">`.

These files are parsed and validated from their standard locations, but are not
implicitly inserted into the runtime `ir.model.access` / `ir.rule` tables during
installation: authorization continues to be enforced by the ACL service from
explicitly installed data rows, so addon installation never silently widens
access rights. An addon that wants its security declarations enforced must have
them installed as ordinary data rows through `ModuleManager`.

`run-tests.sh`, `run-server.sh`, and `docker/Dockerfile` compile every
`*.java` file under `addons/` (including `models/` and `controllers/`) against
the core classes and copy every file under `addons/` into the classpath output
directory (`out/addons/`), preserving the package layout. The two shell entry
scripts clear stale `out/addons` resources before copying so removed package
files never linger on the classpath. The host launcher calls
`AddonPackage.registerAll` followed by `ModuleManager.restore(store)`.

The JavaScript component runner is a lightweight tag registry rather than
Odoo's QWeb/OWL asset pipeline: components are plain browser scripts that mount
into the content container and use the `jodoo` dataset and controller APIs.
There is no server-side JavaScript execution, no Python `ir.actions.server`
execution (server actions run authored code blocks, compiled Java handlers,
model methods or safe `Expr` formulas), no TLS or session-cookie authentication (controller `auth='user'`
relies on the `uid` supplied by the caller, as in the rest of the JSON-RPC
surface), no runtime translation loading from `i18n/`, and no addon hot-reload
without restarting the process or upgrading the module through `ModuleManager`.
Only `static/` files and `icons/icon.png` of installed addons are served;
`manifest.toml`, `data/`, `views/`, `security/`, `i18n/`, `models/`,
`controllers/`, and `actions/` are not exposed as static files.
