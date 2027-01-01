# Project Scheduling Spec — Gantt, Resource Availability and Task Constraints

**Status**: Planning and design document (no implementation yet)
**Scope**: Extend `addons/project` with a Gantt view, PMP-grade task constraints, resource availability constraints, and deterministic CPM/resource scheduling. Every model is a JDM `Record<T>` class compiled through `ModelClassCompiler`; every UI unit follows the first-class `runtime.Component` composition contract.
**Related documents**: `docs/PROJECT-ADDON.md`, `docs/DEVELOPER-MODEL-API.md`, `docs/WEB-CLIENT-SPEC.md` (`JWC-VIEW-009`, `JWC-COMP-004`, `JWC-SURF-002`), `docs/WEB-DESIGN-SYSTEM.md`, `docs/ROADMAP.md`, `AGENTS.md` invariants 12, 31, 43; `addons/project/tests/features/project_scheduling.feature`.

## 1. Problem and Goal

`project.task` currently stores `due_date`, `planned_hours`, `effective_hours` and `sequence`; `project.assignment` stores `hours`, `date_start`, `date_end`; `ResourceCalendarService` provides working intervals, worked hours/days, next working moment and duration scheduling. There is no representation for predecessor/successor relations, date bounds, resource unavailability windows, lead/lag, critical path or float. A Gantt bar therefore cannot be derived from a schedule: dragging a bar cannot check whether a successor, a forced date or a calendar conflict is violated.

Goal: make task dates and resource allocations the output of a deterministic, auditable constraint model, with a Gantt view that renders the plan and its diagnostics, and lets users edit only within enforced boundaries.

Non-goals: no external third-party scheduler or chart library, no runtime Python, no duplicated calendar rule engine (all working-time evaluation delegates to `ResourceCalendarService`), no float arithmetic (all hours/money use `DecimalMath` / `sdk.Decimal`), no automatic reassignment of resources without an explicit user action.

## 2. PMP Constraint Taxonomy to Data Model

PMP's four groups are not four parallel enum values. Dependencies have two orthogonal axes (enforcement and origin), dates are bounds on a task's start/finish, resources bound capacity over time, and network logic derives lead/lag and float. Mapping:

| PMP constraint | Representation | Hardness |
| :--- | :--- | :--- |
| Mandatory dependency | `project.task.dependency.enforcement = "mandatory"` (intrinsic, legal or contractual order) | Hard |
| Discretionary dependency | `enforcement = "discretionary"` (best practice / team preference) | Soft (diagnostic) |
| External dependency | `origin = "external"` (non-project activity, not team-controlled) | Hard date boundary or soft link; never auto-shifted |
| Internal dependency | `origin = "internal"` (team-controlled project activity) | Hard when `mandatory`, soft when `discretionary` |
| Must start / must finish on exact date | `date_constraint = "must_start_on" / "must_finish_on"` + `constraint_date` | Hard |
| Start no earlier than / finish no later than | `date_constraint = "start_no_earlier_than" / "finish_no_later_than"` + `constraint_date` | Hard |
| Finish no earlier than / start no later than | `date_constraint = "finish_no_earlier_than" / "start_no_later_than"` + `constraint_date` | Hard upper/lower bound |
| Resource availability | `project.resource.availability` windows + `project.resource.capacity` + `ResourceCalendarService` | Hard for `unavailable` and zero capacity |
| Resource leveling | `project.project.resource_policy = "leveling"` | Soft on dates; may extend project finish |
| Resource smoothing | `project.project.resource_policy = "smoothing"` | Hard invariant: critical path and finish date unchanged |
| Lead / lag | `project.task.dependency.lag_days` (negative = lead/overlap, positive = lag/wait) | Hard on mandatory edges |
| Total / free float | Computed `float_total_days`, `float_free_days`, `is_critical` on `project.task` | Derived |
| Enterprise environmental factors | Date-bounded `project.environment.constraint` windows + `resource.calendar` attendance/leaves + `project.project.calendar_id` | Hard blackout / boundary |

### 2.1 New JDM models (`addons/project/models/`)

All classes extend `Record<T>`, declare `_name` / `_rec_name`, and are registered through `ProjectModels.modelClasses()` (or a dedicated `ProjectScheduleModels` `AddonCode` listed in `manifest.toml` `code`). `ProjectDefs.defs()` stays the compatibility projection.

**`ProjectDependency` — `project.task.dependency` (`_rec_name = "name"`)**
- `name` = `fields.Char().required()`
- `predecessor_id` = `fields.Many2one(ProjectTask.class).required().ondelete(OnDelete.CASCADE)`
- `successor_id` = `fields.Many2one(ProjectTask.class).required().ondelete(OnDelete.CASCADE)`
- `enforcement` = `fields.Selection("mandatory", "discretionary").required().defaultValue("mandatory")`
- `origin` = `fields.Selection("internal", "external").required().defaultValue("internal")`
- `relation_type` = `fields.Selection("FS", "SS", "FF", "SF").required().defaultValue("FS")`
- `lag_days` = `fields.Integer().defaultValue(0)` (working days; negative = lead)
- `active` = `fields.Boolean().defaultValue(true)`
- `@Constraint`: `predecessor_id != successor_id`; no duplicate active pair `(predecessor_id, successor_id, relation_type)`; `external` edges cannot be auto-shifted by the scheduler.

**`ProjectResourceAvailability` — `project.resource.availability` (`_rec_name = "name"`)**
- `name` = `fields.Char().required()`
- `resource_id` = `fields.Many2one(ProjectResource.class).required().ondelete(OnDelete.CASCADE)`
- `date_start`, `date_end` = `fields.Date().required()`
- `availability` = `fields.Selection("available", "unavailable").required().defaultValue("unavailable")`
- `capacity_override` = `fields.Float()` (limited quantity/hours per working day inside the window)
- `reason` = `fields.Char()`
- `active` = `fields.Boolean().defaultValue(true)`
- `@Constraint`: `date_end >= date_start`; `capacity_override` finite and non-negative when present; `unavailable` windows reject a positive `capacity_override`.

**`ProjectEnvironmentConstraint` — `project.environment.constraint` (`_rec_name = "name"`)**
- `name` = `fields.Char().required()`
- `project_id` = `fields.Many2one(ProjectProject.class).ondelete(OnDelete.CASCADE)`
- `date_start`, `date_end` = `fields.Date().required()`
- `kind` = `fields.Selection("regulatory", "organizational", "market").required().defaultValue("regulatory")`
- `description` = `fields.Text()`
- `active` = `fields.Boolean().defaultValue(true)`
- Captures the date-bounded subset of enterprise environmental factors; non-date organizational standards remain expressed through `resource.calendar` attendance/leaves and `project.project.calendar_id`.

**Additions to existing JDM classes**
- `ProjectTask`: `date_start` (`Date`), `date_end` (`Date`), `duration_days` (`Integer > 0`), `milestone` (`Boolean`), `date_constraint` (`Selection("none", "must_start_on", "must_finish_on", "start_no_earlier_than", "start_no_later_than", "finish_no_earlier_than", "finish_no_later_than")`, default `"none"`), `constraint_date` (`Date`), `schedule_mode` (`Selection("asap", "alap")`, default `"asap"`), `float_total_days` (`Integer`), `float_free_days` (`Integer`), `is_critical` (`Boolean`), `schedule_state` (`Selection("unscheduled", "scheduled", "constraint_violation", "resource_conflict")`, default `"unscheduled"`).
  - `due_date` keeps its existing meaning as the overdue/deadline field; `action_postpone` and `action_escalate_overdue` are unchanged. When `due_date` is set and `date_constraint = "none"`, the solver treats it as an upper bound equivalent to `finish_no_later_than` unless the task's `constraint_date` explicitly overrides it.
  - `date_end` is the canonical Gantt bar finish; for non-milestone tasks `date_start <= date_end`. A milestone has `duration_days = 0` and `date_start = date_end`.
  - `ProjectTask.write` validates that a manual edit never violates a hard constraint; an invalid direct edit is rejected with a diagnostic instead of silently storing an infeasible bar.
- `ProjectProject`: `calendar_id` (`Many2one("resource.calendar")`) for environmental attendance/leave boundaries, `deadline` (`Date`) for the project finish ceiling, `resource_policy` (`Selection("none", "leveling", "smoothing")`, default `"none"`).
- `ProjectResource`: existing `calendar_id`, `resource_id` and `capacity` remain the default availability source; `ProjectResourceAvailability` layers bounded exceptions on top.

## 3. Constraint Solver Contract

`ProjectScheduleService` (`addons/project/models/`, pure Java, no ORM writes during validation) is the single source of scheduling truth. The browser never computes dates or float.

### 3.1 Time base

Working-day indices are derived from `ResourceCalendarService`:
- Project calendar = `project.project.calendar_id` if set, else the calendar of the assigned `project.resource` (when a task has one active assignment), else `ResourceCalendarService` default calendar.
- A day is a working day when `ResourceCalendarService.workingIntervalsFor(...)` for that calendar returns non-empty intervals; non-working days and calendar leaves are skipped.
- `duration_days` counts working days, not calendar days. Working-day index `d` maps to an ISO date through the calendar's ordered working days. All hour sums and capacity comparisons use `DecimalMath` (`HALF_UP`, 2 decimals for output).

### 3.2 Dependency edges and lead/lag

For edge `P -> S` with `lag = lag_days` (working days; `lag < 0` is lead) and relation `R`, constraints on working-day indices are:

```text
FS:  S.start >= P.end   + lag + 1
SS:  S.start >= P.start + lag
FF:  S.end   >= P.end   + lag
SF:  S.end   >= P.start + lag
```

Only active edges between active tasks are evaluated. `mandatory` edges are hard; `discretionary` edges produce a soft warning when violated and never block scheduling. `external` edges cannot be moved by leveling or smoothing: the internal successor is shifted instead, or a `constraint_violation` diagnostic is returned.

Cycles in the active `mandatory` graph fail closed (`cycle` diagnostic listing the task ids); no partial write occurs.

### 3.3 Forward pass (earliest dates)

Topological order over hard edges; for each task:
- `ES = max(calendar start, start_no_earlier_than / must_start_on date, all mandatory predecessor bounds from §3.2)`.
- `EF = ES + duration_days - 1` for normal tasks; `EF = ES` for milestones.
- Apply hard upper bounds (`finish_no_later_than`, `must_finish_on`, `start_no_later_than`, `due_date` fallback, `project.deadline`): if an upper bound conflicts with `ES`/`EF`, emit `constraint_violation` with the conflicting bound and task id.
- Reject any working day inside a `project.environment.constraint` blackout window; if a task interval overlaps a blackout, emit `environment_violation`.

### 3.4 Backward pass (latest dates, float, critical path)

Reverse topological order; project finish ceiling = `min(project.deadline, max(EF))` when `deadline` is set, otherwise `max(EF)`:
- `LF = min(ceiling, finish_no_later_than / must_finish_on date, mandatory successor bounds inverted from §3.2)`.
- `LS = LF - duration_days + 1` (normal tasks), `LS = LF` for milestones.
- `float_total_days = LS - ES`; `float_free_days = min(successor ES - EF - lag adjustment)` over outgoing hard edges, `0` for terminal tasks.
- `is_critical = float_total_days <= 0`.
- `schedule_mode = "alap"` schedules the task at `LS`/`LF` instead of `ES`/`EF`, keeping all computed floats unchanged.

### 3.5 Resource feasibility, leveling and smoothing

For each `project.resource` and working day in the schedule horizon:
- Effective daily capacity = `resource.capacity`, overridden by the innermost applicable `ProjectResourceAvailability` row (`unavailable` => `0`; `available` with `capacity_override` => that override value, otherwise the base capacity), bounded by `ResourceCalendarService` working days for that day.
- Allocated hours = `DecimalMath` sum of `confirmed`/`planned` `project.assignment` hours distributed evenly over the assignment's working days. Overload = allocated > effective capacity; emit `resource_conflict` with resource id, day, allocated and capacity.
- `resource_policy = "none"`: report conflicts without moving tasks.
- `resource_policy = "leveling"`: shift offending tasks (preferring largest `float_total_days`, then smallest `sequence`, then smallest `id`) to the earliest feasible later slots; this MAY move critical tasks and extend the project finish date. Report the new finish date and any remaining hard-constraint conflict.
- `resource_policy = "smoothing"`: shift only tasks with `float_total_days > 0`, strictly within `[ES, LS]` and without changing `is_critical`, critical path task set, or project finish date. If a conflict cannot be resolved under that invariant, leave dates unchanged and emit `resource_conflict`.

Smoothing invariant is verified by comparing the baseline critical path signature `(ordered critical task ids, project finish date)` before and after the shift; any change aborts the shift.

### 3.6 Public methods (JDM)

- `project.task.validate_schedule(Env env, List<Object> domain)` — MODEL method; dry-run returning `{ diagnostics, critical_path, project_finish, total_float_summary }`, writes nothing.
- `project.task.action_schedule(Env env, List<Object> domain)` — MODEL method; computes and writes `date_start`, `date_end`, `duration_days`, `float_total_days`, `float_free_days`, `is_critical`, `schedule_state` for the selected tasks inside one transaction; fails closed on any hard diagnostic (`cycle`, `constraint_violation`, `environment_violation`).
- `project.project.action_level_resources()` / `project.project.action_smooth_resources()` — RECORD methods delegating to `ProjectScheduleService` with the project's `resource_policy`, writing only when the policy invariant holds.
- `project.task.gantt_data(Env env, List<Object> domain, Map<String, Object> kw)` — MODEL read projection for the Gantt view (§4.2), ACL-enforced through the caller's `Env`.

All methods take the caller's `Env`; `AccessError` maps to `403` on controller routes. Uninstall withdraws all new models, views, menus, ACLs and routes in one generation.

## 4. Gantt Client Contract

### 4.1 View stack integration

`gantt` is already a `JWC-VIEW-009` record-family view type in `docs/WEB-CLIENT-SPEC.md` §10 / `runtime` view type family table; no new family classification is needed. Implementation follows the existing `project_board` composition pattern:

1. Generic `runtime.GanttView extends runtime.ViewComponent` with `static get template() { return "web.GanttView"; }`, registered by `runtime.viewRegistry.add("gantt", GanttView, { sequence: 40 })` and `runtime.registerViewDescription("gantt", ...)` so `resolveViewDescription("gantt")` resolves it.
2. Addon `ProjectGanttView extends runtime.GanttView` with `static get viewType() { return "gantt"; }`, registered as `js_class="project_gantt"` via `runtime.resolveViewDescription("gantt")` + `sdk.registry.category("views").add("project_gantt", descr, { force: true })`, overriding only domain-specific decoration (critical path highlight, dependency arrows, constraint/resource markers).
3. Templates registered through declared `web.assets_qweb` / `web.assets_backend` bundle assets: `web.GanttView` owns timeline header, rows, bars, dependency SVG layer and control-panel overlays; `project.ProjectGanttBar` composes bar label, constraint badge and resource-load badge. All structural markup lives in QWeb templates; JS uses `Component.add(child, "slot")` and `escapeHtml`. No inline `style` attributes (CSP-safe classes only), no external chart library, and timeline geometry arithmetic goes through `sdk.Decimal` (no raw JS float arithmetic).

`views/project_views.xml` adds `view_task_gantt` (`type="gantt"`, `js_class="project_gantt"`, `default_scale="week"`) and `project.action_project_gantt` (`view_mode="gantt,list,form"`) plus a root menu entry under `Project Management`. The arch declares `name`, `project_id`, `date_start`, `date_end`, `duration_days`, `milestone`, `date_constraint`, `constraint_date`, `schedule_mode`, `float_total_days`, `float_free_days`, `is_critical` and `schedule_state`; dependency and resource overlays arrive through `gantt_data` rather than task arch fields.

### 4.2 Data and interaction contract

`project.task.gantt_data(domain, kw)` returns a single deterministic payload using `DecimalMath`-rounded values:

```json
{
  "scale": "week",
  "date_start": "2026-01-05",
  "date_end": "2026-03-31",
  "tasks": [{"id": 1, "name": "...", "date_start": "...", "date_end": "...",
             "duration_days": 5, "float_total_days": 0, "is_critical": true,
             "schedule_state": "scheduled", "project_id": 1}],
  "dependencies": [{"id": 1, "predecessor_id": 1, "successor_id": 2,
                    "enforcement": "mandatory", "origin": "internal",
                    "relation_type": "FS", "lag_days": 0}],
  "constraints": [{"task_id": 2, "date_constraint": "start_no_earlier_than",
                   "constraint_date": "2026-02-01"}],
  "resource_load": [{"resource_id": 3, "date": "2026-01-06",
                     "allocated_hours": 10.0, "capacity": 8.0, "conflict": true}],
  "diagnostics": [{"code": "resource_conflict", "task_ids": [2],
                   "resource_id": 3, "message": "..."}]
}
```

Interactions and their server boundary:
- Move/resize bar -> `call_kw("project.task", "write", [[id], {date_start, date_end}])`; the JDM `write` rejects hard-constraint violations and returns the diagnostic message.
- Connect two bars -> `call_kw("project.task.dependency", "create", [vals])`; self-loop, duplicate and cycle checks are server-side.
- Control-panel buttons: `Schedule`, `Level Resources`, `Smooth Resources`, `Validate` -> `action_schedule`, `action_level_resources`, `action_smooth_resources`, `validate_schedule`; the view reloads `gantt_data` and renders `diagnostics` in the notification service without mutating on validation failure.
- Overlays: critical path, total float, resource load, environmental blackout windows; all toggles are local reactive state (`useState`) with no URL side effects.
- Read permissions: `gantt_data` respects model/field/record ACLs; tasks the caller cannot read are omitted and never leak through dependencies or diagnostics.

### 4.3 HTTP endpoints (optional phase 3 surface)

`GET /project/schedule/gantt` (`auth='user'`, `type='json'`) -> `gantt_data`; `POST /project/schedule/validate`, `/project/schedule/run`, `/project/schedule/level`, `/project/schedule/smooth` (`auth='user'`, `type='json'`) -> `validate_schedule`, `action_schedule`, `action_level_resources`, `action_smooth_resources`. Each invokes the corresponding JDM method on the caller's `Env`.

## 5. Security, Data and Lifecycle

- New models get `ir.model.access.csv` rows mirroring the five existing `project.*` rows (read/create/write/unlink for the project group; no silent privilege widening during installation, consistent with `docs/PROJECT-ADDON.md` §8).
- No scheduling records are installed by default; `data/project_demo.xml` may gain one optional dependency and one availability row under `demo` for demonstration only.
- `@Constraint` guards and `ProjectTask.write` / `ProjectDependency.create` / `ProjectResourceAvailability.create` validation are the primary fail-closed boundary; `ProjectScheduleService.validate` is the transactional gate before any write.
- Uninstalling `project` removes the three new models, their fields/buttons/views/actions/menus, ACL rows and controller routes in the same registry generation.

## 6. Phased Delivery and Verification Gates

| Phase | Deliverable | Gate |
| :--- | :--- | :--- |
| P1 | JDM models (`project.task.dependency`, `project.resource.availability`, `project.environment.constraint`), `ProjectTask`/`ProjectProject` schedule fields, `@Constraint` guards, ACL rows, manifest registration | `./run-tests.sh` green; JDM compilation + constraint red/green BDD for all four PMP groups |
| P2 | `ProjectScheduleService` + `validate_schedule` / `action_schedule` / `action_level_resources` / `action_smooth_resources`; CPM forward/backward pass, lead/lag, resource capacity, leveling/smoothing invariant, fail-closed diagnostics | Full Java BDD green (scenarios in `project_scheduling.feature`), exact-decimal assertions, cycle and infeasible-bound rejection |
| P3 | `runtime.GanttView`, `project_gantt` js_class, QWeb templates, `gantt_data`, view/action/menu/asset declarations, controller endpoints, browser smoke screenshots | `./run-tests.sh` green, real-browser Gantt rendering and interaction verification, screenshots saved under `artifacts/screenshots/` |

## 7. Gherkin Traceability

`addons/project/tests/features/project_scheduling.feature` specifies the observable behavior for: dependency enforcement/origin and lead/lag, date bounds, resource availability and leveling/smoothing invariants, enterprise environmental blackout windows, CPM critical path and float, fail-closed diagnostics, `gantt_data` projection, and Gantt view/action/menu/ACL exposure. Every `Scenario` maps to one `@Test` method in `ProjectSchedulingBddTest.java` (declared under `[tests] java`) in the same commit as its implementation.
