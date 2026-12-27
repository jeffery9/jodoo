# jodoo

**A pure JDK 17, zero-dependency dynamic Odoo core prototype**: no generated model Java classes, no Python execution. It runs Odoo-style core semantics on the JVM using "metadata + ordered function-layer chains + generation-immutable `Registry`".

Fundamental difference from Odoo: Odoo synthesizes a Python `class` via `MetaModel.type()` during registry loading (method resolution relies on MRO and `super()`); jodoo composes each module's declarative contribution `ModelDef` into an immutable `Model` metadata object, stores records in a generic `(model, id) → Map<String, Object>` map in `Store`, and organizes methods as `Method` first-class function layers with `Call.invokeSuper`. See [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md).

## 1. Design Constraints

- **No model class generation**: no ClassLoader, no bytecode generation, no per-model DDL; a model change only composes and atomically publishes a new `Registry` generation.
- **Generation isolation**: an `Env` is pinned to a single `Registry` generation; `RegistryManager` publishes new generations through an `AtomicReference<Registry>`, and in-flight `Env` instances continue to execute against the old view.
- **Zero third-party dependencies**: only `java.*` and `com.sun.net.httpserver`; the test framework is also implemented with native JDK facilities.
- **Separation of specification and verification**: `features/*.feature` and addon-owned `addons/<name>/tests/features/*.feature` are pure Gherkin behavioral specifications (neither parsed nor executed); verification is performed exclusively by `TestRunner` executing Java test cases.

## 2. Quick Start

Requirement: **JDK 17+**.

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh                                   # Compile src + test and run the full suite
./run-tests.sh --filter InheritanceTest --stack  # Filter by class/method name and print stack traces
./run-tests.sh --list                            # List all test cases
./run-tests.sh --quiet --json out-test/report.json
```

Equivalent manual commands:

```bash
javac -d out $(find src -name '*.java')
javac -d out-test -cp out $(find test -name '*.java')
java -cp out:out-test jodoo.core.test.TestRunner
./run-js-tests.sh                                                # Executable browser SDK tests (node:test)
```

Current baseline: **1033 PASS / 0 FAIL** Java cases plus **157 PASS / 0 FAIL** JavaScript tests (200 production source files under `src/`, 61 core + 8 addon-owned `.feature` specifications, 105 core registered test classes plus 10 addon-owned Java test classes). No `main` demonstration or self-check entry points are placed under `src/`; build-time WebAssembly generation lives in `host/WasmBuild.java`, and verification is unified through `./run-tests.sh` (`TestRunner` followed by `run-js-tests.sh`).

### Startup Entry Point

```bash
./run-server.sh                                                  # Compile src + start http and cron roles (jodoo.properties if present)
./run-server.sh --config jodoo.properties.example --set server.port=8069
./run-server.sh --check                                          # Print effective configuration and roles, then exit
./run-server.sh --no-compile --help                              # Skip javac and show options
```

`run-server.sh` compiles `src/`, `addons/*/src/*.java`, and `host/*.java` into `out/` and launches `jodoo.host.JodooServerMain`. The host-side launcher lives outside `src/` (production `src/` ships no `main`), composes `RegistryPresets.withResModels(WorkerDefs.defs())` (meta-model, IR, Odoo base `res.*`, and worker models), resolves `JodooConfig`, discovers all addons in `addons/` (including the Odoo-style `web` addon) through `AddonPackage.registerAll` and restores persisted enablement through `ModuleManager.restore(store)`, then starts both roles through `WorkerSupervisor`. A JVM shutdown hook drains HTTP requests and cron jobs on `SIGINT`/`SIGTERM`. `--set key=value` maps to `-D` system properties (highest precedence). Endpoints: `/web`, `/web/app.css`, `/web/app.js`, `/web/apps`, `/web/bootstrap`, `/web/view`, `/web/session`, `/web/action/load`, `/web/dataset/*`, installed addon controller routes such as `/todo/ping`, `/todo/code/info`, and `/todo/task/<int:id>/done`, `/jsonrpc`, `/admin`, `/health`, `/health/live`, `/health/ready`. Copy `jodoo.properties.example` to `jodoo.properties` for a 28-key starting point (`worker.ownerId` defaults to a generated UUID).

For multi-VM deployment, share one `Store` across processes with `--store-dir <dir>` (pure-JDK `host/FileStore.java`) or `--jdbc-url <url>` (`JdbcStore` over PostgreSQL), and enable `registry.syncEnabled=true`; setting `registry.notifyMode=pg_notify` adds PostgreSQL `LISTEN/NOTIFY` wakeups so peers converge on the new `Registry` generation without waiting for a poll cycle. Nodes publish declarative `ModelDef` snapshots to `jodoo.registry_log` and converge on the same global generation. See [docs/REGISTRY-SYNC.md](./docs/REGISTRY-SYNC.md).

### Minimal Usage Example (illustrative, exception handling omitted)

```java
RegistryManager mgr = new RegistryManager(List.of(
    ModelDef.define("demo", "demo.order")
        .field(FieldDef.of("name", FieldType.CHAR).required(true).build())
        .field(FieldDef.of("qty", FieldType.INTEGER).defaultValue(1).build())
        .method("double_qty", (c, a) -> {
            int id = c.ids.get(0);
            int qty = ((Number) c.env.read(c.model.name, id, "qty")).intValue();
            c.env.write(c.model.name, c.ids, Map.of("qty", qty * 2));
            return true;
        })
        .build()));

Env env = new Env(mgr.current(), new MemoryStore());
int id = env.create("demo.order", Map.of("name", "SO-1"));
env.invoke("demo.order", List.of(id), "double_qty");   // qty = 2
```

`RpcServer(manager, store[, modules][, metaModels, irModels, resModels])` provides pure JDK HTTP endpoints `/jsonrpc`, `/admin`, and `/health`; the host calls `start(port)` and the server ships no `main`. Meta-model, IR, Odoo base `res.*`, and worker models are all opt-in (`RegistryPresets.withMetaModels` / `withIrModels` / `withResModels` / `withWorkerModels`), with the enablement dependency `metaModels → irModels → resModels`.

Two first-class worker roles are provided: `http` (`JodooServer`: connection/request permits, body cap, dispatch timeout or opt-in `directDispatch` high-throughput path, `X-Request-Id`, `/health/live` and `/health/ready`, graceful drain) and `cron` (`WorkerPool`: multiple `Worker` instances sharing one durable `jodoo.job` queue with lease-epoch fencing, exponential backoff, dead-lettering, and `ir.cron` scheduling). `WorkerSupervisor` starts either role independently or both together from one `JodooConfig`; `MemoryStore` is lock-free with per-model `ConcurrentHashMap` tables and copy-on-write rows. See [docs/SERVER-AND-WORKER.md](./docs/SERVER-AND-WORKER.md) and [docs/CONCURRENCY-AND-SCALING.md](./docs/CONCURRENCY-AND-SCALING.md).

Startup settings can be loaded from a UTF-8 `.properties` file via `JodooConfig.load(Path)` (`cfg.server()` / `cfg.worker()` / `cfg.registry()`), with strict 29-key validation and precedence `builder defaults → properties file → JODOO_* environment → -D system properties`. See [docs/CONFIGURATION.md](./docs/CONFIGURATION.md).

## 3. Directory Navigation

| Path | Responsibility |
| :--- | :--- |
| [docs/README.md](./docs/README.md) | **Documentation index**: documented and planned documents, reading paths, authoring conventions |
| [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) | Runtime form, method inheritance/overriding, performance characteristics, and optimization route |
| [docs/ROADMAP.md](./docs/ROADMAP.md) | Evolution recommendations and priority route (a recommendation list, not verified capabilities) |
| [docs/ORM-SEMANTICS.md](./docs/ORM-SEMANTICS.md) | `Env` transactions, `Expr`/`Domain`, rank settlement, constraints, `ondelete`, `_inherits` proxies |
| [docs/META-MODEL.md](./docs/META-MODEL.md) | `ir.model*` isomorphism, codec, `sync`/`define_model`/`reload`, method-layer boundary |
| [docs/MODULE-LIFECYCLE.md](./docs/MODULE-LIFECYCLE.md) | Module manifest/graph, install/upgrade/uninstall, `ir.module*` catalog linkage |
| [docs/IR-AND-RES.md](./docs/IR-AND-RES.md) | `ir.ui.view`/`ir.ui.menu`/`ir.actions*`, `res.*` declarations and derived-field synchronization |
| [docs/SERVER-AND-WORKER.md](./docs/SERVER-AND-WORKER.md) | Bounded HTTP server, admission gates, graceful drain, durable `jodoo.job` queue, lease epochs, `ir.cron` runner |
| [docs/CONFIGURATION.md](./docs/CONFIGURATION.md) | UTF-8 `.properties` startup configuration, 29-key schema, override precedence, strict validation, and boundaries |
| [docs/CONCURRENCY-AND-SCALING.md](./docs/CONCURRENCY-AND-SCALING.md) | `http` and `cron` worker roles, `WorkerSupervisor`, multi-instance `WorkerPool`, lock-free `MemoryStore`, direct-dispatch mode, and measured RPS |
| [docs/REGISTRY-SYNC.md](./docs/REGISTRY-SYNC.md) | Cross-VM registry generation synchronization: declarative codec, `jodoo.registry_log`, PostgreSQL `LISTEN/NOTIFY` wakeup, conflict merge, `/admin` controls, and multi-VM host deployment |
| [docs/ACCESS-CONTROL.md](./docs/ACCESS-CONTROL.md) | Three-layer access control: `AccessControl` SPI, `ir.model.access`, `FieldDef.groups`, `ir.rule`, and `Env` checkpoints |
| [docs/WEB-ADDON.md](./docs/WEB-ADDON.md) | Odoo-style `web` addon package (`addons/web`), backend web layer (`src/jodoo/core/web`), layered semantic SDK and component runtime, `apps/web-client` bridge and progressive shell surfaces, Odoo-style `define`/`patch` loader, classpath resources, webclient protocol, tabbed shell, and ACL integration |
| [docs/TODO-ADDON.md](./docs/TODO-ADDON.md) | External `addons/` packages, Java-defined models, methods and HTTP controller routes, addon CRUD overrides, view object buttons, typed XML data with `ref`, browser asset serving, and the `todo.board` JavaScript component |
| [AGENTS.md](./AGENTS.md) | Agent operating contract: class map, 36 core invariants, test plan, BDD/TDD loop, modularization boundaries |
| `features/` | 61 core Gherkin behavioral specifications (pure specifications); addon-owned specifications live under `addons/<name>/tests/features/` |
| `addons/*/tests/` | Addon-owned Java/JS tests and feature specifications declared by `[tests]` in each addon `manifest.toml` (`java`, `js`, `features`) |
| `addons/todo/` | External Odoo-style `todo` addon following the Odoo physical layout: `manifest.toml`, `README.rst`, `DESCRIPTION.rst`, `icons/icon.png`, `models/TodoModels.java`, `controllers/TodoControllers.java`, `actions/TodoServerActions.java`, `views/todo_views.xml` with object buttons, `data/todo_server_actions.xml`, `data/todo_demo.xml`, `security/`, `i18n/`, `static/description/index.html`, and `static/src/` JavaScript board component |
| `addons/ai/` | Odoo-style `ai` addon package depending on `base` and `web`: generation-scoped AI contributions through `AiModels implements AddonCode` — read-only `partner_count` tool, `scripted` model provider, internal agent roles and the `partner_review` (named provider, `partner_count` + `search_read` allowlist) and `partner_summary` agent skills; addon-owned `ai.agent` and `ai.agent.skill` management models (`models/AiDefs.java`, `models/AiConfigService.java`, `security/ir.model.access.csv`) with validated create/write method layers and runtime resolution of active records; primary list/form/search views, a session kanban board, window actions, `ai.console` and `ai.chatbox` client actions and nested menus in `views/ai_views.xml`, plus dedicated `static/src/js/ai_console.js` (session kanban board, chatbox RPC composer and management console with agent/skill sections) and `static/src/css/ai_console.css`; addon-owned `tests/features/agent_skills.feature`, `tests/features/ai_console.feature`, `tests/features/ai_agent_management.feature`, `tests/java/jodoo/addons/ai/AgentSkillBddTest.java`, `AiConsoleBddTest.java`, `AiAgentManagementBddTest.java` and `tests/js/ai_console.test.js`; opt-in, not auto-installed |
| `addons/document/` | Odoo-style `document` addon depending on `hr` and `web`: documents, immutable versions, shares, access grants over hr organization units, review rounds, unit distributions, append-only audit and attachment links through `DocumentDefs`, `DocumentService`, `DocumentWorkflowService`, `DocumentAccessService`, `DocumentAuditService`, `DocumentModels` and `security/ir.model.access.csv`; primary list/form/search/kanban views, window actions, `document.workspace` client action and nested menus in `views/document_views.xml`, plus dedicated `static/src/js/document_workspace.js` (workflow board kanban renderer and workspace composer) and `static/src/css/document_workspace.css` |
| `addons/hr/` | Odoo-style `hr` addon: organization unit hierarchy, employees with the sole `res.users` bridge, assignment history and org business activities through `HrDefs`, `HrOrgService`, `HrModels` and `security/ir.model.access.csv` |
| `addons/mail/` | Odoo-style `mail` addon: `mail.thread` mixin, chatter, followers, activities, `mail.alias` routing and persistent `mail.inbound.message` state through `MailDefs`, `MailService`, `MailInboundRouter`, `InboundMessageService`, `MailModels` and `MailTrackHook` |
| `addons/message_center/` | Odoo-style `message_center` addon depending on `base`, `mail`, `hr` and `web`: in-place extension of `mail.inbound.message` with owner, assigned unit and access scope, `mail.inbound.message.access` grants, channel-agnostic safe listing/filtering, linked business record display and access enforcement through `MessageCenterDefs`, `MessageCenterService`, `MessageCenterModels` and `security/ir.model.access.csv`; primary views, window actions, `message_center.inbox` client action and nested menus in `views/message_center_views.xml`, plus dedicated `static/src/js/message_center.js` (inbox board kanban renderer and inbox component) and `static/src/css/message_center.css` |
| `src/jodoo/core/` | Production implementation, partitioned into `meta/`, `orm/`, `runtime/`, `module/`, `ir/`, `res/`, `http/`, `worker/`, `config/`, `web/`; `web/` is the backend web layer (`WebBackend`, `WebApp`, `WebClientProtocol`, `SsrRenderer`, `web/wasm/`), while the Odoo-style `web` addon package lives in `addons/web/` |
| `test/jodoo/core/` | Zero-dependency test framework, 1:1 feature scenario tests under `bdd/`, and mirrored subsystem unit tests |
| `run-tests.sh` | Single verification entry point (Java `TestRunner` + `run-js-tests.sh`) |
| `run-js-tests.sh` | Executable browser SDK test entry point using Node's built-in `node:test` |
| `run-server.sh` | Server startup entry script (compiles `src/` and `host/*.java` into `out/`, launches `jodoo.host.JodooServerMain`) |
| `host/JodooServerMain.java`, `host/FileStore.java`, `host/WasmBuild.java` | Host-side `main` entry points composing `JodooConfig`, `RpcServer`, `WorkerSupervisor`, `RegistrySync`, optional shared file store, and deterministic build-time WebAssembly kernel generation |
| `jodoo.properties.example` | Sample UTF-8 startup configuration copied to `jodoo.properties` |

## 4. Implemented Capabilities Overview

- **Declarations and inheritance**: `_name` / `_inherit` (in-place extension, prototype, multiple-parent mixin) / `_inherits` (proxy fields and create/write pass-through), `AbstractModel` mixins, `_rec_name` / `_rec_names_search`.
- **ORM and expressions**: `Env` CRUD with undo-log transactions, `Query` Domain/order/offset/limit, `Expr` DSL computed fields with rank topological settlement, constraints, `ondelete` propagation, `ReadGroup` aggregation, `ir.model.data` external identifiers.
- **Dynamic evolution and meta-model**: bidirectional isomorphism between `ir.model` / `ir.model.fields` / `ir.model.constraint` and `ModelDef`, record-driven schema evolution; `Expr` compute rules can be rewritten online; Java method layers come only from `baseDefs` or in-process `addMethod`.
- **Modules and infrastructure**: `ModuleManifest`/`ModuleGraph` lifecycle, `ir.ui.view`/`ir.ui.menu`/`ir.actions*`, `ir.module*` catalog synchronization, the full Odoo base `res.*` family, connection pool, and DDL-free `JdbcStore`.
- **Agent runtime and generation-scoped agent skills**: `jodoo.core.agent` provides the LLM-agnostic `ModelProvider` SPI, `OpenAiModelProvider` and the allowlisted `ToolRegistry`; `AddonCode` contributes AI tools, model-provider factories, internal agent roles and agent skills through `AiContributions` published atomically with each `Registry` generation and withdrawn on uninstall/rollback. `AgentSkillService` validates skill declarations and their tool allowlist against the current generation, composes `Skill <name>: <description>` plus instructions into the session system prompt (`ai.agent.session.system_prompt` / `system_prompt_hash`), restricts the loop to the declared tools, audits `skill` on `ai.agent.session` and `ai.agent.run`, executes tools on the caller's `Env` under ACL and neutralization gates, and exposes `ai_agent_skill_list` / `ai_agent_skill_describe` / `ai_agent_skill_run` over JSON-RPC; the opt-in `addons/ai` package ships the `partner_count` tool, `scripted` provider and `partner_review` / `partner_summary` skills, with addon-owned `ai.agent` and `ai.agent.skill` management records validated against the same specs and resolved from active stored rows after generation declarations, primary list/form/search views for every AI model, a `ai_session_board` session kanban renderer, window actions, `ai.console` and `ai.chatbox` client actions and nested menus served from `views/ai_views.xml` plus dedicated `ai_console.js`/`ai_console.css` assets (chatbox skill selection, prompt dispatch through `ai_agent_skill_run` / `ai_agent_run` and transcript inspection, and a management console summarizing model counts, agent definitions, managed skills, available skills and recent sessions, runs, objectives and dead letters).
- **Two worker roles and concurrency**: `http` bounded admission, probes, and graceful drain with optional `directDispatch` high-throughput mode; `cron` multi-instance `WorkerPool` over a durable `jodoo.job` queue with lease-epoch fencing, backoff, dead-lettering, global per-kind slots, and `ir.cron` scheduling; lock-free `MemoryStore`; `/admin worker_roles` and `WorkerSupervisor` lifecycle coordination.
- **Startup configuration**: `JodooConfig` UTF-8 `.properties` loader for server, worker, and registry sync settings with strict 29-key validation and deterministic `defaults → file → environment → system properties` precedence; `./run-server.sh` host entry point with `--store-dir` shared file store and `--jdbc-url` shared JDBC store.
- **Cross-VM registry sync**: `RegistrySync` + `RegistryJournal` + `DeclarativeModelDefCodec` propagate declarative `ModelDef` snapshots across VMs sharing one `Store`, align global generations with `RegistryManager.applySynced`, preserve `Env` generation pinning, resolve concurrent local mutations by snapshot merge, and expose `/admin registry_sync_status` / `registry_sync_now`; `PgRegistrySignal` adds optional PostgreSQL `LISTEN/NOTIFY` wakeups on top of the poll fallback.
- **Attachments and three-layer access control**: `ir.attachment` derives checksum, size, mimetype and index content from Base64 data with token generation and deduplication; `AclService` enforces model rights, field groups, and record rules through `Env` for both JSON-RPC and the webclient.
- **Document addon and persistent inbound messages**: `addons/document/` depends on `hr` and `web` and installs documents, immutable versions with SHA-1/size/mimetype metadata, shares with expiry/revocation/read-scope resolution, public/unit/restricted/private access scopes over `hr.org.unit` with active `hr.org.assignment` membership and explicit grants, official drafting/review/publication/distribution workflow states with append-only audit trails, and idempotent attachment links through compiled `AddonCode`; `addons/mail/` stores idempotent `mail.inbound.message` rows (`received`/`verified`/`routed`/`dead_letter`), routes through `MailInboundRouter` in a transaction, keeps dead-letter listings safe, replays up to `MAX_REPLAYS=3` and blocks on neutralization before persistence. The `message_center` addon extends `mail.inbound.message` with owner/unit/access scope fields and grants, lists email, SMS and HTTP inbound messages with safe summaries, opens messages with ACL-checked linked business records and enforces public/unit/restricted/private scopes over `hr.org.unit` memberships. Both addons ship primary list/form/search/kanban views, window actions and nested menus in `views/*.xml`, a client action component tagged for the webclient (`document.workspace` in `addons/document/static/src/js/document_workspace.js`, `message_center.inbox` in `addons/message_center/static/src/js/message_center.js`), `js_class` kanban board subclasses with metadata badges (`document_workflow_board`, `message_inbox_board`), dedicated offline CSS using `web` community palette tokens, manifest `[assets]` bundle declarations and addon-owned JS tests; the document workspace composes official drafts through the model-level `document.document.draft` method and the message inbox lists safe summaries, filters by channel/state and opens detail with linked business records without leaking inaccessible names.
- **HR organization units and business activities**: `addons/hr/` installs `hr.org.unit`, `hr.employee` and `hr.org.assignment`, validates unique codes and active parents, rejects cycle or archived reparenting, guards archiving against active children/employees/assignments, hires employees with unique numbers and a single active employee per `res.users` bridge, keeps one active assignment through transfer/end/archival history, appoints subtree managers, computes root paths and descendant-aware headcount, and leaves `hr.employee.user_id` as the only employee/user bridge.
- **Web addon and webclient**: `addons/web/` is an Odoo-style addon installed by `ModuleManager`, with `manifest.toml`, `data/web_views.xml`, and `static/index.html`/`app.css`/`app.js` read from the package classpath rather than inlined in Java; `src/jodoo/core/web/` is the backend web layer (`WebBackend`, `WebApp`, `WebClientProtocol`), where `WebApp` is the unified `/web/*` entry point for the installation gate, shell and binary assets, launcher endpoints, and protocol delegation. Its browser app loads a dependency-free semantic SDK (`addons/web/static/sdk/`: event bus, Python-like expression/domain/modifier evaluators, cached view IR compiler with `searchSpec`/`layout`, `SearchManager`, RPC client, session, record proxy, `DisplayNames` name cache, onchange manager, action manager and component registries), a component `runtime` (`addons/web/static/runtime/`: composable stores (`Store`, `ViewStore`, `AsyncGate`), ordered registries, field widgets, `ShellChrome` child components, `ViewBuilder`, Search/List/Form/Kanban/Graph/Pivot/Calendar/Dashboard view components, `MenuTree`, progressive shell surface outlets / takeover gate and `window.jodooBridge` addon bridge), and an Odoo-style `define`/`require`/`patch`/`unpatch` module loader before the thin `app.js` shell assembly, serving a CSP-restricted tabbed shell, session/action/dataset endpoints, and the list/form/search/kanban/graph/pivot/calendar/dashboard view family under three-layer ACL. Search view filters and separator groups compile to flat Odoo prefix domains, form arch groups and reactive modifiers render from IR, relational labels and many2one selectors resolve through ACL-checked `name_get`, URL hash preserves view state across reloads, one scoped async generation gate and `renderToken` discard stale responses with per-view isolated records, form edits call `/web/dataset/onchange` and apply computed field diffs silently, the list view exports UTF-8 CSV, the notification center tracks typed unread messages with mark-all-read and clear-all, shell and API responses carry `X-WebClient-Shell`, HTTP CSP and `nosniff`/cache headers, and dataset endpoints report the active `Registry` generation. `ViewIrCompiler` compiles view XML into semantic JSON IR ahead of the client, `SsrRenderer` outputs ACL-filtered first-screen HTML with an inert JSON hydration payload that the browser hydrates without inline JS, `sdk/shell.js` supplies DI services, progressive shell surfaces, a command palette, drawer, light/dark theme and accessible skeleton/empty states, and a build-time pure-JDK WebAssembly MVP domain kernel (`addons/web/static/wasm/domain.wasm`) is preferred by `sdk.Domain.evaluate` with automatic JavaScript fallback. `docker/` provides a multi-stage Dockerfile and single-node/cluster Compose topologies.
- **External addons, controllers, model methods and JavaScript components**: `addons/` is discovered from the classpath by `AddonPackage`; `addons/todo` defines `todo.task`/`todo.project` fields, all model methods (`action_start`, `action_done`, `action_toggle_star`, `action_set_priority`, `board_summary`, `action_archive_tasks`, CRUD overrides with `invokeSuper`, `action_postpone`, `action_escalate_overdue`), and all eleven HTTP controller routes in `TodoModels.java` and `TodoControllers.java` (`AddonCode.models()`/`methods()`/`controllers()`/`serverActions()`), plus authored `ir.actions.server` code blocks and compiled handlers executed through `/web/action/run` and JSON-RPC `ir.actions.server.run`, packaged in the standard Odoo directory layout (`views/`, `data/`, `security/`, `i18n/`, `icons/`, `static/description/`), alongside XML views/actions/menus with xmlid references and a `todo.board` JavaScript component (columns, cards, search, filters, create/edit, star, state transitions, delete) loaded through `/web/bootstrap` assets and dispatched by `ir.actions.client` tag. Declarative JSON models and controllers remain supported as compatibility paths.

## 5. Boundaries and Next Steps

Known semantic boundaries (no Python translator, no HTTP authentication/TLS/session cookie, method bodies cannot be defined by the meta-model or JSON, limited scope of cross-model dot-path dependency triggering, etc.) are listed in full in [AGENTS.md §5](./AGENTS.md); performance measurements and the optimization route are in [docs/ARCHITECTURE.md §3](./docs/ARCHITECTURE.md). Documentation set construction and the planned mechanism documents are in [docs/README.md](./docs/README.md); prioritized evolution recommendations are in [docs/ROADMAP.md](./docs/ROADMAP.md).

## 6. License

jodoo and its bundled addons (`addons/base`, `addons/document`, `addons/hr`, `addons/mail`, `addons/message_center`, `addons/todo`, `addons/web`) are licensed under the
GNU Affero General Public License, version 3 (AGPL-3.0); see [LICENSE](./LICENSE) for the full text.
New addons scaffolded by `skills/jodoo-addon-dev-assistant` inherit `AGPL-3` by default.
All code contributors must sign the [CLA](./CLA.md) with `git commit -s`; see [CONTRIBUTING.md](./CONTRIBUTING.md) and the CI workflow in `.github/workflows/ci.yml`.

