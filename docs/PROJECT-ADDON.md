# External Addons and the Project Module

`addons/` at the repository root holds Odoo-style business addons that follow the
Odoo addon physical layout with compiled Java in place of Python modules. They
are discovered from the classpath, installed through `ModuleManager`, and
contribute Java-defined models, fields, method layers and HTTP controller routes,
XML initialization data, browser assets, and JavaScript client components.
`addons/project` is the reference implementation: a project management addon with
service resource management covering projects, tasks, a service catalog, service
resources and resource allocations, a `js_class` kanban renderer over the standard
webclient view stack, controller endpoints, and model methods authored entirely in
Java inside the addon package.

## 1. Odoo Physical Layout

```
addons/
└── project/
    ├── manifest.toml                     # Odoo-style __manifest__.py equivalent
    ├── README.rst                        # Package layout and installation notes
    ├── DESCRIPTION.rst                   # Application description
    ├── icons/icon.png                    # Application icon
    ├── models/
    │   └── ProjectModels.java               # Models, fields and method layers
    ├── controllers/
    │   └── ProjectControllers.java          # HTTP controller routes
    ├── actions/
    │   └── ProjectServerActions.java        # Compiled ir.actions.server handlers
    ├── views/
    │   └── project_views.xml                # Views, actions and menus for the five models
    ├── data/
    │   ├── project_server_actions.xml       # ir.actions.server records
    │   ├── project_reports.xml              # QWeb report template and report actions
    │   └── project_demo.xml                 # Demo records (not auto-loaded)
    ├── security/
    │   ├── ir.model.access.csv           # Model access declarations (five rows)
    │   └── project_security.xml             # Record rule declarations (three rules)
    ├── i18n/
    │   └── project.pot                      # Translation template
    ├── tests/
    │   ├── features/project_management.feature
    │   ├── java/jodoo/addons/project/ProjectAddonTest.java
    │   ├── java/jodoo/addons/project/ProjectManagementBddTest.java
    │   └── js/project.test.js
    └── static/
        ├── description/index.html        # Customer-facing description page
        └── src/
            ├── css/project_board.css        # Kanban card badge stylesheet
            ├── scss/project_board.scss      # Board styles compiled into the CSS bundle
            ├── xml/project_board.xml        # QWeb template project.Board
            └── js/project_board.js          # project_board js_class kanban renderer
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
path list; `project` declares `installable`,
`sequence`, `data`, `demo`, `code`, `"web.assets_backend"`, and `icon`;
`models` and `controllers` are optional compatibility keys for addons
that choose declarative JSON contributions. `project` sets `auto_install = true`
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

`ProjectModels.models()` returns five `AddonCode.ModelSpec` entries with typed
`FieldDef` instances and `rec_name`:

- `project.project` (`rec_name` `name`) - `name`, `code`, `description`, `state`
  (`draft,in_progress,done,cancelled`), `priority` (`low,normal,high`),
  `date_start`, `date_end`, `budget`, `manager_id` (`project.resource`),
  `color`, `active`.
- `project.task` (`rec_name` `name`) - `name`, `description`, `state`
  (`todo,in_progress,done,cancelled`), `priority` (`low,normal,high`),
  `due_date`, `is_starred`, `sequence`, `project_id` (`project.project`),
  `service_id` (`project.service`), `planned_hours`, `effective_hours`, `active`.
- `project.service` (`rec_name` `name`) - `name`, `code`, `category`
  (`consulting,implementation,support,maintenance,training`), `unit`
  (`hour,day,fixed`), `rate`, `billable`, `description`, `active`.
- `project.resource` (`rec_name` `name`) - `name`, `code`, `resource_type`
  (`human,equipment,facility`), `capacity`, `cost_rate`, `service_ids`
  (`project.service`), `description`, `active`.
- `project.assignment` (`rec_name` `name`) - `name`, `task_id` (`project.task`),
  `project_id` (`project.project`), `resource_id` (`project.resource`), `service_id`
  (`project.service`), `hours`, `date_start`, `date_end`, `state`
  (`planned,confirmed,done,cancelled`), `description`.

`ModuleManager.defsFor` publishes them as `ModelDef` contributions attributed to
the `project` module in the same generation as the addon's method layers, with no
JSON model file, Python interpreter, or generated Java model class involved.

`views/project_views.xml` uses Odoo `<record id="..." model="..."><field ...>`
syntax. Two additions make Odoo-style data files work with jodoo's typed fields:

- `<field name="..." ref="project.action_project_board"/>` or `ref=".menu_project"`
  produces a `ModuleManifest.XmlRef`; `ModuleManager.resolveValues` resolves it
  to `model,id` for `REFERENCE` fields or to an integer id for relational
  fields (`MANY2ONE`/`ONE2MANY`/`MANY2MANY`), throwing on unresolved xmlids.
- XML text values are coerced to the target `FieldDef`'s `INTEGER`, `FLOAT`,
  `BOOLEAN`, or `MANY2ONE` type before `Env.create`/`Env.write` validation.

The views file registers seventeen primary views (`list`, `form` and `search` for
project, task, service, resource and assignment, plus `kanban` and `gantt` views for
tasks), seven `ir.actions.act_window` actions (`project.action_project_board` with
`view_mode="kanban,list,form"`, `project.action_project_gantt` with
`view_mode="gantt,list,form"`, `project.action_project_task`,
`project.action_project_project`, `project.action_project_service`,
`project.action_project_resource` and `project.action_project_assignment`), and eight menus
chained by `parent_id` and `action` references under the `Project Management` root
application menu (`web_icon` `lucide:briefcase`). Each row receives a
`project.<xmlid>` external identifier. `data/project_demo.xml` holds nine sample
records (two services, two resources, one project, two tasks and two assignments)
with xmlid references; it is declared under `demo` rather than `data`, so a
standard installation does not load demo records, while
`AddonPackage.parseXmlData` can parse and validate it directly.

## 3. Model Method Layers

`ProjectModels.methods()` returns `AddonCode.MethodSpec` entries; each binds a Java
`jodoo.core.meta.Method` body to a model and is appended as an outermost
`ModelDef.extendFor` layer attributed to `project`, so it is callable through
`Env.invoke`, JSON-RPC `call_kw`, `/web/dataset/call_kw`, controller routes, and
`Call.invokeSuper`. The framework still supports declarative `AddonMethod`
layers in `models/*.json` for backward compatibility, but `project` uses Java for
every method.

`project.task` implements seventeen method layers:

- CRUD overrides `create`, `write`, `unlink` and `search_read` (§7).
- State transitions `action_start`, `action_done`, `action_cancel`,
  `action_reset`, plus view buttons `action_mark_high` and `action_archive`.
  `action_done` rejects completing a cancelled task before writing `done`.
- `action_toggle_star`, which reads each record's current `is_starred` flag and
  writes its negation independently.
- `action_set_priority(priority)`, which validates the argument and writes it.
- `board_summary`, which groups active tasks by `state` through `read_group`.
- `action_postpone(days)` and `action_escalate_overdue()` (§4).
- `action_assign_resource(resource_id, hours=8)` - validates the resource
  (exists and active), rejects cancelled/inactive tasks, creates a
  `project.assignment` inheriting the task's project and service, and returns the
  created assignment ids.
- `action_log_time(hours)` - validates positive hours, rejects cancelled tasks
  and accumulates `hours` into `effective_hours` rounded to two decimals.

`project.project` implements six layers: `action_archive_tasks`, which searches
`project.task` with `[["project_id", "in", ids]]` and writes `active=false` to the
matches; lifecycle transitions `action_start`, `action_complete` (rejects
projects with active open tasks) and `action_cancel`, plus `action_reset`; and
`project_summary`, which aggregates `tasks_by_state` and `assignments_by_state`
through `read_group` together with `planned_hours`, `effective_hours` and
`allocated_hours`.

`project.service` implements five layers: `create`, `write` (trim and require
`name`, trim `code`), `calculate_cost(hours)` (validates positive hours and
returns `rate * hours` rounded to two decimals), `action_archive` and
`action_restore`.

`project.resource` implements five layers: `create`, `write` (require `name`,
validate positive `capacity` and non-negative `cost_rate`), `action_archive`,
`action_restore` and `workload_summary` (sums hours of `planned` and `confirmed`
assignments per resource and returns total hours and assignment counts).

`project.assignment` implements seven layers: `create`, `write` (validate hours,
name and date ranges, inherit project and service from the task, reject
cancelled/inactive tasks and archived resources, reject mismatched services);
`action_confirm`, `action_done` (requires `confirmed` and accumulates `hours`
into the task's `effective_hours`), `action_cancel`, `action_reset` (lifecycle
guards on done/cancelled states) and `action_reassign(resource_id)` (only open
assignments can change resource).

## 4. Java Business Logic

An addon ships real Java code under `models/`, `controllers/` and `actions/`
and declares its entry classes in `manifest.toml`:

```toml
code = ["jodoo.addons.project.models.ProjectModels",
        "jodoo.addons.project.controllers.ProjectControllers",
        "jodoo.addons.project.actions.ProjectServerActions"]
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
- `modelClasses()` (optional, default empty) — ordered `Class<? extends Record<?>>`
  list of static-`_name`/`_inherit` model classes compiled into `ModelSpec` /
  `ExtensionSpec` / `MethodSpec` contributions; addons that do not implement `AddonCode` may list
  the same classes in `manifest.toml` `model_classes` (see §9 and
  `docs/DEVELOPER-MODEL-API.md`).

Handlers receive `(Env env, AddonController.Request request)`, where `Request`
carries `addon`, `route`, `httpMethod`, `path`, `query`, `body`, and `uid`.
`auth='none'` passes a null `Env` (pure-code endpoints), `auth='public'` a
superuser `Env`, and `auth='user'` an `Env` pinned to the caller's uid. All
ORM operations inside methods and handlers go through `Env`, preserving
generation pinning and three-layer access control; `AccessError` maps to `403`.

`ProjectModels.java` demonstrates:

- Overriding `project.task.create`, `write`, `unlink` and `search_read` in Java to
  trim task names, protect starred tasks from deletion and apply a default
  `sequence, id` ordering, delegating to the base ORM layer via
  `Call.vals()` / `Call.superWith(vals)` / `Call.invokeSuper` and using the
  Odoo-style `self` facade (`Call.write`, `Call.read`, `Call.create`,
  `Call.unlink`) for recordset actions (§7).
- `project.task.action_postpone(days)` — validates a 1..365 day count, computes a
  new `due_date` with `java.time.LocalDate` from the current date or today, and
  writes through `Env`.
- `project.task.action_escalate_overdue()` — builds a prefix domain for active
  overdue non-high tasks with `searchRead` and raises their priority to `high`.
- `project.task.action_assign_resource`, `action_log_time`, `project.service.calculate_cost`,
  `project.resource.workload_summary`, `project.project.project_summary` and the
  `project.assignment` lifecycle — validate capacities, rates, hours, services and
  date ranges, aggregate workloads and roll up allocated/effective hours through
  `CallContext`/`Env` reads, writes and `readGroup`, keeping every write on the
  addon's ACL-enforced `Env`.

No source compilation, class generation, Python interpreter, or third-party
scripting engine happens at runtime: addon Java sources are compiled by the
build alongside the core, and installation only wires the already-compiled
classes into the Registry and router. Uninstalling the addon removes its model
definitions, method layers, server action handlers and routes on the next
Registry generation.

`ProjectServerActions.serverActions()` exports `project.archive_done`, a
`ServerActionHandler` that archives active `project.task` records already in the
`done` state and returns the archived count. `data/project_server_actions.xml`
declares four bound `ir.actions.server` records on `project.model_project_task`:
`server_action_archive_done` (`state=code`, `code=project.archive_done`),
`server_action_archive_done_code` (`state=code`, inline `for`/`if` code block that
archives done tasks and returns the active count),
`server_action_mark_high` (`state=object`, `method=action_mark_high`), and
`server_action_escalate_overdue` (`state=object`,
`method=action_escalate_overdue`). Executing any of them via
`/web/action/run`, JSON-RPC `ir.actions.server.run`, or `ServerActionService`
uses the caller's `Env`, so ACLs and record rules apply to the business code.

## 5. Controller Endpoints

All `project` HTTP endpoints are implemented in `ProjectControllers.controllers()`
using `AddonController.code`, equivalent to `@http.route` on an Odoo
`http.Controller`. `AddonPackage.controllers` returns them in declaration
order, and `AddonRouter` matches them against installed addons in module install
order. Uninstalling an addon immediately withdraws its routes. The framework
retains `AddonController.fromMap` and `controllers/*.json` parsing for
declarative addons, though the `project` addon does not use them.

- Route templates support Odoo `<int:name>` / `<name>` and `{name}` segments;
  integer segments are parsed into `Integer` path parameters exposed through
  `request.path()`.
- `auth`: `none` (no `Env`), `public` (superuser `Env`), or `user` (requires an
  explicit positive `uid` from query or JSON body, otherwise `400`).
- `type`: `json` wraps the result with `generation`, `route`, and `addon`;
  `http` returns a string result directly with `content_type` (default
  `text/html; charset=utf-8`).

`project` exposes twenty-seven Java handlers:

| Route | Auth | Type | Behavior |
| :--- | :--- | :--- | :--- |
| `/project/ping` | `none` | `json` | Returns `{"status":"ok","addon":"project"}` |
| `/project/board/banner` | `none` | `http` | Returns `project board ready` as `text/plain` |
| `/project/board/summary` | `public` | `json` | Invokes `board_summary` |
| `/project/task/<int:id>/start` | `user` | `json` | Invokes `action_start` |
| `/project/task/<int:id>/reset` | `user` | `json` | Invokes `action_reset` |
| `/project/task/<int:id>/done` | `user` | `json` | Invokes `action_done` |
| `/project/task/<int:id>/star` | `user` | `json` | Invokes `action_toggle_star` |
| `/project/task/<int:id>/priority` | `user` | `json` | Invokes `action_set_priority` with `body.priority` |
| `/project/task/<int:id>/postpone` | `user` | `json` | Invokes `action_postpone` with `days` from body or query |
| `/project/task/escalate_overdue` | `user` | `json` | Invokes `action_escalate_overdue` |
| `/project/task/<int:id>/assign` | `user` | `json` | Invokes `action_assign_resource` with `resource_id` and `hours` |
| `/project/task/<int:id>/log_time` | `user` | `json` | Invokes `action_log_time` with `hours` |
| `/project/project/<int:id>/start` | `user` | `json` | Invokes `action_start` on a project |
| `/project/project/<int:id>/complete` | `user` | `json` | Invokes `action_complete` on a project |
| `/project/project/<int:id>/summary` | `public` | `json` | Invokes `project_summary` |
| `/project/resource/<int:id>/workload` | `public` | `json` | Invokes `workload_summary` |
| `/project/service/<int:id>/quote` | `public` | `json` | Invokes `calculate_cost` with `hours` from body or query |
| `/project/assignment/<int:id>/confirm` | `user` | `json` | Invokes `action_confirm` |
| `/project/assignment/<int:id>/done` | `user` | `json` | Invokes `action_done` |
| `/project/assignment/<int:id>/cancel` | `user` | `json` | Invokes `action_cancel` |
| `/project/assignment/<int:id>/reassign` | `user` | `json` | Invokes `action_reassign` with `resource_id` |
| `/project/code/info` | `none` | `json` | Returns `{"addon":"project","engine":"java"}` |
| `/project/schedule/gantt` | `user` | `json` | Invokes `gantt_data` with `domain` and `scale` |
| `/project/schedule/validate` | `user` | `json` | Invokes `validate_schedule` |
| `/project/schedule/run` | `user` | `json` | Invokes `action_schedule` |
| `/project/schedule/level` | `user` | `json` | Invokes `action_level_resources` |
| `/project/schedule/smooth` | `user` | `json` | Invokes `action_smooth_resources` |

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
whose root menu has no action opens its first actionable child menu. Client
action components MUST follow the component composition and template-file
convention in `docs/WEB-ADDON.md` §7: render from template files registered in
`runtime.templates` and compose lower-level components instead of returning
inline structural HTML from JavaScript.

`addons/project/static/src/js/project_board.js` does not define a page. It registers an
Odoo-style `js_class` view description (`project_board`) whose Controller extends the
generic `runtime.KanbanView`, and overrides only `cardDecoration` to add priority,
due-date and project badges. The webclient view stack owns the page:

- `project.action_project_board` is an `ir.actions.act_window` with
  `view_mode="kanban,list,form"`, so the board opens the `ir.ui.view` kanban arch
  through `ViewBuilder` / `View` / `WithSearch`, with the standard control panel,
  search view, pager and view switcher.
- `view_task_kanban` declares `js_class="project_board"` and `default_group_by="state"`.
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

`static/src/css/project_board.css` only styles the card badges (`.o_project_badges`,
`.o_project_badge`, including `.o_project_service_id`) using local CSS custom properties
with fallbacks and system fonts; `static/src/scss/project_board.scss` styles the
board container and compiles into the CSS bundle. No external URL or third-party
library appears in any addon asset.

The Gantt view follows the same view-stack composition contract. Generic
`runtime.GanttView` (`addons/web/static/runtime/gantt-view.js`, template
`web.GanttView`) calls `project.task.gantt_data`, renders a CSS-class-only
timeline with no inline styles under the strict `style-src` CSP, and exposes
`Validate`, `Schedule`, `Level`, `Smooth` and Day/Week/Month controls. The addon
`project_gantt` `js_class` (`static/src/js/project_gantt.js`) extends
`runtime.GanttView` to add PMP decorations (critical path, total float, date
constraint and conflict badges) and composes the external QWeb partial
`project.GanttSummary` (`static/src/xml/project_gantt.xml`) through the
`ganttFooterMarkup` hook. `view_task_gantt` declares `js_class="project_gantt"`
and `default_scale="week"`; `project.action_project_gantt` opens it with
`view_mode="gantt,list,form"` from the `Gantt` menu under `Project Management`.
All dates, dependency edges, date bounds, resource load and diagnostics are
computed server-side by `ProjectScheduleService` from `ResourceCalendarService`
working days and `DecimalMath` hour sums; the browser never computes dates or
float. See `docs/PROJECT-SCHEDULING-SPEC.md` for the full constraint contract.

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

`ProjectModels.java` declares CRUD override layers on four models:

- `project.task`: `create(vals)` trims `name` and rejects blank names before
  delegating; `write(ids, vals)` trims `name` when present and rejects blank
  updates; `unlink(ids)` refuses to delete starred tasks (`is_starred=true`)
  before delegating to the cascade-aware `Env.unlink`; `search_read(domain,
  fields, kw)` adds `order="sequence, id"` only when the caller did not supply
  an explicit order, then delegates.
- `project.service`: `create` and `write` trim `name`/`code` and require a
  non-blank service name.
- `project.resource`: `create` and `write` trim `name`/`code`, require a non-blank
  resource name, validate positive `capacity` and non-negative `cost_rate`.
- `project.assignment`: `create` and `write` validate positive `hours` and optional
  `date_start`/`date_end` ordering, require a non-blank name, inherit project
  and service from the task, and reject cancelled/inactive tasks, archived
  resources and mismatched services.

`views/project_views.xml` binds Java model methods with Odoo-style
`<button type="object" name="..." string="..." class="..."/>` inside form, list
and kanban archs. `static/app.js` parses the arch returned by
`/web/dataset/load_views`, extracts `<button type="object">` nodes with a
`/^[a-z][a-z0-9_]*$/` method name, renders them in the form modal actions or
on list rows and kanban cards, and calls `/web/dataset/call_kw` with the
selected record ids on click. `action_mark_high` and `action_archive` are
implemented in `ProjectModels.java` for form/list buttons; kanban buttons call
`action_toggle_star` and `action_done`, the project form calls `action_start`,
`action_complete`, `action_cancel`, `action_reset` and `action_archive_tasks`,
and the service/resource/assignment forms bind `action_archive`/`action_restore`
and `action_confirm`/`action_done`/`action_cancel`/`action_reset`.

Object buttons are the only arch elements interpreted by the browser shell:
there is no `type="action"` / `type="url"` button handling, modifier
evaluation, or QWeb interpreter. Uninstalling the addon withdraws its CRUD
layers, view data and buttons in one atomic `Registry` generation.

## 8. Security, Translations and Build

`AddonPackage.accessCsv(addon)` parses the Odoo-standard nine-column
`security/ir.model.access.csv` (stripping a UTF-8 BOM when present) into
`AccessRow` records with `id`, `name`, `modelRef`, `groupRef`, and four boolean
permission flags. `AddonPackage.translations(addon)` discovers catalog files
under `i18n/` in deterministic order. `security/project_security.xml` follows the
Odoo `<record model="ir.rule">` format with `<field name="domain_force">` and
declares three rules (`rule_project_task_starred`, `rule_project_resource_active` and
`rule_project_assignment_active`); `security/ir.model.access.csv` holds five access
rows covering `project.task`, `project.project`, `project.service`, `project.resource` and
`project.assignment`.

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

`manifest.toml` declares addon-owned tests through `[tests] java`, `js` and
`features` (`ProjectAddonTest.java`, `ProjectManagementBddTest.java`, `project.test.js` and
`project_management.feature`); `host/AddonTests` emits those paths and the test
runner compiles and executes them against the installed addon while keeping
`*/tests` out of served assets and production outputs.

The JavaScript component runner is a lightweight tag registry rather than
Odoo's QWeb/OWL asset pipeline: registered components are plain browser scripts
invoked with `mount(container, action, jodoo)` and use the `jodoo` dataset and
controller APIs. Their rendering MUST still follow the component composition and
template-file convention in `docs/WEB-ADDON.md` §7. There is no server-side
JavaScript execution, no Python `ir.actions.server`
execution (server actions run authored code blocks, compiled Java handlers,
model methods or safe `Expr` formulas), no TLS or session-cookie authentication (controller `auth='user'`
relies on the `uid` supplied by the caller, as in the rest of the JSON-RPC
surface), no runtime translation loading from `i18n/`, and no addon hot-reload
without restarting the process or upgrading the module through `ModuleManager`.
Only `static/` files and `icons/icon.png` of installed addons are served;
`manifest.toml`, `data/`, `views/`, `security/`, `i18n/`, `models/`,
`controllers/`, and `actions/` are not exposed as static files.

## 9. Typed Java model classes (static `_name` / `_inherit`, R51)

Besides declarative `AddonCode.models()` / `extensions()` / `methods()` records,
addons may declare model classes carrying Odoo-style static attributes (`_name`,
`_inherit`, `_inherits`, `_rec_name`, `_abstract`, flags) and extending
`jodoo.core.orm.Record<T>`. They are
listed explicitly — either returned from `AddonCode.modelClasses()` or named in
`manifest.toml` `model_classes` as fully qualified class names (validated
against the class-name pattern, loaded with `Class.forName`, no classpath
scanning). `AddonPackage.modelClasses(addon)` merges both sources in
declaration order and rejects duplicates or non-`Record` classes.
`ModelClassCompiler` validates static declarations, public no-argument constructors,
static immutable `Field<T>` declarations, public instance `RECORD` methods,
public static `MODEL` methods with injected `Env`, public instance
`CrudMethods.BASE` overrides (as `UNDECLARED` layers with arity, parameter-type
and return-type validation plus camelCase aliases), Java `computeMethod`
declarations (value-returning or void, including inherited non-model parent
compute methods, with return-type validation), static flags (`_transient`, `_transient_max_hours`,
`_transient_max_count`, `_immutable`, `_rec_names_search`), invalid `@Constraint`
declarations and unsupported parameter types before any generation is
published, rejecting overloads, static CRUD declarations, invalid CRUD
parameter counts/types/return types, invalid compute return types and invalid
flag or compute combinations. `@Constraint`
methods add `ModelDef` constraints and run through the existing `Env.flush`
constraint layer; static `_inherits` `Map<String,String>` entries compile to `ModelDef`
`_inherits` delegation links; `Field.computeMethod` fields evaluate stored
computes through `Env.flush` (void methods batch once per flush) and non-stored
computes on read (void methods batch once per read batch), with extension
compute overrides wrapping the base layer; typed `Record`/`ModelSet` accessors
(including `searchRead`/`readGroup`/`nameSearch` and `getRaw`) route through
CRUD overrides with read-override re-entrancy protection; `Record.getMany2one` / `related` return validated typed comodel
recordsets and `setMany2one` / `setRelated` enforce comodel and `Env` identity;
and `ModelApiSchema` plus `ModelIntrospector` expose JSON Schema
(`json_schema_dialect`/`json_schema`) and per-source `annotation_sources` metadata. The resulting `ModelDef` contributions enter
`ModuleManager.defsFor` after the addon's existing catalog/code contributions;
`_name` model names are owned for uninstall cleanup while extension targets are not.
Fixture addons under `test/fixtures/addons/model_api_*` and
`features/developer_model_api.feature` + `DeveloperModelApiBddTest.java` cover
discovery, compilation, typed recordsets, multi-addon ordering, rollback, RPC
parity, compute methods, typed relations, CRUD overrides, model flags and schema
generation; full gate `./run-tests.sh` PASS.
