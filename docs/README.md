# jodoo Documentation Set

`docs/` holds jodoo's **internal technical design documents**: mechanism explanations, architecture decisions, performance analysis, and the evolution route. This file is the sole index of the documentation set; project positioning, invariants, and development workflow remain authoritative in `AGENTS.md` at the repository root.

## 1. Division of Responsibilities

| Path | Nature | Responsibility |
| :--- | :--- | :--- |
| `AGENTS.md` | Operating contract | Project positioning, production class map, 36 core invariants, test plan, BDD/TDD loop, modularization boundaries |
| `docs/` | Technical documentation set | In-depth explanations of implemented mechanisms, semantic comparison with Odoo, performance magnitudes, and optimization routes |
| `features/*.feature`, `addons/*/tests/features/*.feature` | Pure behavioral specifications | Observable behavior in Gherkin; neither parsed nor executed; addon-owned features are declared in `[tests] features` |
| `src/jodoo/core/` | Implementation | Pure JDK 17, zero-dependency runtime |
| `test/jodoo/core/`, `addons/*/tests/java/` | Verification | Zero-dependency JUnit-style framework, 1:1 core feature-split BDD cases, mirrored subsystem unit tests, and addon-owned Java tests discovered through `[tests] java` |

Relationship between the documentation set, code, and specifications: **documents explain "why it is designed this way and how it actually runs"; they neither replace the invariants in `AGENTS.md` nor substitute for `.feature` and Java test cases as acceptance evidence.**

## 2. Documented

| Document | Topic | Status |
| :--- | :--- | :--- |
| [ARCHITECTURE.md](./ARCHITECTURE.md) | Runtime form of dynamic models (metadata object vs Odoo `type()`-generated class), six stages of `Registry.compose`, generation publishing; method-layer chains and `Call.invokeSuper`; complexity model, microbenchmark measurements, hotspot attribution, and optimization route; §6 immutable builder pattern across the six configuration and metadata value objects | Written |
| [ROADMAP.md](./ROADMAP.md) | Evolution recommendations and priority route: performance (R1–R5), database layer and Odoo runtime compatibility (R14–R16, R19–R20), Odoo platform and semantics expansion (R22–R31, including realtime/WebSocket bus), AI agent runtime (R21), semantic gaps (R6–R10, R17–R18), engineering (R11–R12), explicitly rejected directions, staged gates, and evidence index | Written (recommendation list, not verified capabilities) |
| [ORM-SEMANTICS.md](./ORM-SEMANTICS.md) | `Env` transactions and undo log, `Expr`/`Domain` evaluation, rank-ordered compute settlement, constraints, `ondelete` propagation, `_inherits` proxy reads/writes, `XmlIds` | Written |
| [META-MODEL.md](./META-MODEL.md) | `ir.model*` declarative isomorphism, codec round-trip, idempotent `sync`, record-driven evolution, `define_model`/`reload`, and the Java method-layer boundary | Written |
| [MODULE-LIFECYCLE.md](./MODULE-LIFECYCLE.md) | `ModuleManifest`/`ModuleGraph` topology, register/install/upgrade/uninstall with atomic generation publishing, and `ir.module*` catalog synchronization | Written |
| [IR-AND-RES.md](./IR-AND-RES.md) | `ir.ui.view` xpath inheritance, `ir.ui.menu` tree, `ir.actions*` descriptors, `ir.attachment` content-derived metadata and deduplication, Odoo base `res.*` declarations, and service-coordinated derived fields | Written |
| [SERVER-AND-WORKER.md](./SERVER-AND-WORKER.md) | Bounded HTTP server (`ServerConfig`, `JodooServer`, admission gates, graceful drain), durable job queue (`JobQueue`, lease epochs, backoff/dead-letter), `Worker` runner, `ir.cron` scheduling, and admin surface | Written |
| [CONFIGURATION.md](./CONFIGURATION.md) | UTF-8 `.properties` startup loading (`JodooConfig`), 29-key schema, precedence `defaults → file → JODOO_* env → -D system properties`, strict validation, usage, and boundaries | Written |
| [CONCURRENCY-AND-SCALING.md](./CONCURRENCY-AND-SCALING.md) | Two worker roles (`http` and `cron`), `WorkerSupervisor`, multi-instance `WorkerPool`, lock-free `MemoryStore`, direct-dispatch high-throughput mode, and measured RPS | Written |
| [REGISTRY-SYNC.md](./REGISTRY-SYNC.md) | Cross-VM registry generation synchronization: declarative codec, `jodoo.registry_log` journal, `RegistrySignal` / `PgRegistrySignal` PostgreSQL wakeup, `RegistrySync` publish/catch-up/conflict protocol, `/admin` actions, and `--store-dir` / `--jdbc-url` host deployment | Written |
| [ACCESS-CONTROL.md](./ACCESS-CONTROL.md) | Three-layer access control: `ir.model.access` model rights, `FieldDef.groups` / `ir.model.fields.groups` field visibility, `ir.rule` record rules with global AND / group OR combination, `AccessControl` SPI, `Env.sudo()`, JSON-RPC caller identity, and R42 identity-scoped bearer tokens (`ApiTokenService`, hashed `res.users.apikeys`, scope/expiry/revocation, strict `server.apiTokensEnabled` opt-in, `last_used` / secret-free lifecycle audit, bounded `TokenRateLimiter`, R34 neutralization gate and `/jsonrpc` + `/admin` wiring) | Written |
| [WEBHOOKS.md](./WEBHOOKS.md) | R41 declarative webhook subsystem: `webhook.endpoint` / `webhook.delivery` records, loopback SSRF allowlist, secret-free descriptors, R35 masking and at-rest AES-GCM protection, HMAC-signed event fan-out with independent receipts, per-endpoint bounded retry/backoff, scope bounds, secret rotation with config-source resolution and delivery audit, the opt-in `POST /webhook/<id>` HTTP ingress route with R42 token identity, neutralization-gated ingress/egress, bounded timestamp/nonce replay window, caller-ACL enforcement, ORM / `base.automation` / bus event sources and host composition of persisted endpoint records behind the strict `server.webhooksEnabled` key | Written |
| [WEB-ADDON.md](./WEB-ADDON.md) | Physical split between the Odoo-style `web` addon (`addons/web/`) and the backend web layer (`src/jodoo/core/web/`), classpath resource loading, `ModuleManager` lifecycle, route ownership and `WebApp` boundary, layered semantic SDK and browser app, Odoo-style `define`/`patch` module loader, webclient protocol, tabbed shell, and ACL/security boundaries | Written |
| [ADDON-EXTENSION.md](./ADDON-EXTENSION.md) | R43 `_inherit`-style addon incremental model extension: `AddonCode.ExtensionSpec` / `codeExtensions` / `defsFor` composition, additive fields and constraints under ACL, inherited method overrides with `invokeSuper`, generation-scoped uninstall withdrawal, and declared `MODEL` / `RECORD` method kinds with RPC / webclient / controller dispatch | Written
| [AGENT-SKILLS.md](./AGENT-SKILLS.md) | Generation-scoped addon agent skills and agent roles: `AiSkillSpec` / `AiAgentSpec` / `AddonCode.aiSkills()` / `aiRoles()` / `AiContributions` generation publishing and rollback, addon-owned `ai.agent` and `ai.agent.skill` management models with validated CRUD and ACLs, `AgentSkillService` / `AgentRoleService` runtime resolution, prompt composition, `ToolRegistry` allowlist restriction, session/run `skill` and `system_prompt` audit, `ai_agent_skill_list` / `ai_agent_skill_describe` / `ai_agent_skill_run` JSON-RPC, and the promoted `addons/ai` package with its views, chatbox and AI management console | Written | |
| [TODO-ADDON.md](./TODO-ADDON.md) | External `addons/` discovery, `addons/todo` declarative models and model methods, addon CRUD overrides and view object buttons, compiled Java addon business logic (`AddonCode`), typed XML data with `ref`, controller routes, `[assets]` bundle declarations, `window.jodooComponents` registry, and the `todo_board` `js_class` kanban renderer over the standard view stack | Written |
| [BENCHMARK.md](./BENCHMARK.md) | Reproducible HTTP/JSON-RPC comparison of jodoo (memory and JDBC stores) against Odoo 19 on one aligned dynamic model, measured results, `Env.bootstrap` JDBC bottleneck attribution, and fairness boundaries | Written |
| [LAYER-MODEL-MEMO.md](./LAYER-MODEL-MEMO.md) | Deployment layer terminology contract: host Node / VM / JVM / database ENV stack, Registry generation and Store/transaction layers, interface contracts, the documented generation-sync gap, and usage rules for documentation and marketing | Written |

## 3. Planned Documents (Not Yet Written)

None. All mechanism documents originally planned here are now written and registered in §2. Future documentation work is tracked as recommendation R12 in [ROADMAP.md](./ROADMAP.md); **planned or recommended items do not imply implemented or verified capabilities**.

## 4. Reading Paths

1. **First contact**: `AGENTS.md` §1–§3 (verification entry point, class map, invariants) → §2 of this file (documentation index) → `docs/ARCHITECTURE.md`.
2. **Runtime and method inheritance**: `docs/ARCHITECTURE.md` §1–§2, alongside `test/jodoo/core/test/InheritanceTest.java`, `MixinTest.java`, and `EvolutionTest.java`.
3. **Performance and bottlenecks**: `docs/ARCHITECTURE.md` §3, alongside `MemoryStore.java`, `Env.java`, and `Query.java`.
4. **Preparing a code change**: `AGENTS.md` §4.1 (BDD/TDD loop and commit gate) → core `features/*.feature` or addon `addons/<name>/tests/features/*.feature` → the corresponding `*BddTest` (declared in the addon `manifest.toml` when addon-owned).
5. **Evolution recommendations**: `docs/ROADMAP.md` §1 overview → §2–§7 categorized recommendations → §9 staged gates (all items are recommendations, not implemented capabilities).
6. **Mechanism deep dive**: `docs/ORM-SEMANTICS.md` (runtime execution) → `docs/META-MODEL.md` (declarative evolution) → `docs/MODULE-LIFECYCLE.md` (module catalog) and `docs/IR-AND-RES.md` (IR and base `res.*`).
7. **Server and background work**: `docs/SERVER-AND-WORKER.md` §2 (HTTP admission and drain) → §3 (durable job state machine and cron) → `features/server_worker.feature` and `ServerWorkerBddTest.java`.
8. **Startup configuration**: `docs/CONFIGURATION.md` §2 (precedence) → §3 (29-key reference) → §5 (usage), alongside `features/configuration.feature` and `ConfigTest.java`.
9. **Worker roles and throughput**: `docs/CONCURRENCY-AND-SCALING.md` §1 (`http`/`cron` roles and `WorkerSupervisor`) → §2 (lock-free store) → §3–§4 (direct dispatch and measured RPS), alongside `features/worker_roles.feature`, `features/concurrency_scaling.feature`, `WorkerPoolTest.java`, and `ConcurrencyTest.java`.
10. **Construction convention**: `docs/ARCHITECTURE.md` §6 (immutable builder pattern: two families, lifecycle, `toBuilder` copy-with, validation boundaries) → `docs/CONFIGURATION.md` §4 (builder delegation) → `src/jodoo/core/worker/WorkerConfig.java`, `src/jodoo/core/ModelDef.java`.
11. **Multi-VM registry sync**: `docs/REGISTRY-SYNC.md` §1 (Odoo DB signaling comparison) → §2 (codec, journal, signal bus, coordinator) → §3 (protocol properties and conflicts) → §4 (PostgreSQL `--jdbc-url` + `pg_notify` and `--store-dir` deployment), alongside `features/registry_sync.feature`, `RegistrySyncBddTest.java`, `RegistrySyncTest.java`, and `PgRegistrySignalTest.java`.
12. **Access control**: `docs/ACCESS-CONTROL.md` §1 (SPI and `Env` identity views) → §2–§4 (model, field and record layers) → §5 (JSON-RPC caller uid) → §6 (R42 API tokens) → §7 (boundaries), alongside `features/access_control.feature`, `features/access_tokens.feature`, `AccessControlBddTest.java`, `AccessTokensBddTest.java`, and `AclServiceTest.java`.
13. **Web addon and webclient**: `docs/WEB-ADDON.md` §1 (package layout) → §2 (lifecycle and classpath resources) → §3–§4 (routes, protocol and browser client) → §5 (ACL and security boundaries) → §6 (`WebApp` boundary and retention) → §7 (semantic SDK and layered browser app) → §8 (Odoo-style `define`/`patch` loader), alongside `features/webclient.feature`, `WebClientBddTest.java`, `WebAppTest.java`, and `WebClientProtocolTest.java`.
14. **External addons, controllers and the todo board**: `docs/TODO-ADDON.md` §1 (Odoo physical layout) → §2 (Java-defined models and typed XML data) → §3 (model method layers) → §4 (compiled Java business logic) → §5 (controller endpoints) → §6 (assets, icon and description page) → §7 (CRUD overrides and view buttons) → §8 (security, translations and build), alongside `features/addons.feature`, `AddonsBddTest.java`, `AddonPackageTest.java`, `AddonExtensionsTest.java`, `AddonCodeTest.java`, and `addons/todo/`.
15. **Declarative webhooks**: `docs/WEBHOOKS.md` §1–§2 (endpoint and audit records, allowlist and masking) → §3 (signed fan-out and delivery audit) → §4 (inbound replay window) → §5 (HTTP ingress) → §6 (event sources and host composition) → §7 (boundaries), alongside `features/webhook.feature` and `WebhookBddTest.java`.
16. **Addon model extension**: `docs/ADDON-EXTENSION.md` §1 (declaration) → §2 (composition and ACL) → §3 (uninstall) → §4 (declared method kinds) → §5 (example and verification), alongside `features/addon_extension.feature`, `AddonExtensionBddTest.java` and the test fixture `test/fixtures/addons/extension_demo/`.
17. **Agent skills**: `docs/AGENT-SKILLS.md` §1 (declaration) → §2 (generation publishing and validation) → §3 (skill execution and audit) → §4 (JSON-RPC, chatbox/console and the `ai` addon) → §5 (boundaries), alongside `features/agent_skills.feature`, `AgentSkillBddTest.java`, `addons/ai/tests/features/agent_skills.feature`, `addons/ai/tests/features/ai_console.feature`, `addons/ai/tests/features/ai_agent_management.feature`, `addons/ai/tests/java/jodoo/addons/ai/AgentSkillBddTest.java`, `addons/ai/tests/java/jodoo/addons/ai/AiConsoleBddTest.java`, `addons/ai/tests/java/jodoo/addons/ai/AiAgentManagementBddTest.java`, and `addons/ai/tests/js/ai_console.test.js`.

## 5. Authoring Conventions

1. **Evidence standard**: mechanism descriptions must correspond to the actual implementation in `src/jodoo/core/` and cite file paths and line numbers; performance numbers must state the environment, model scale, and "one-off microbenchmark" qualification, never presenting a single measurement as a production commitment.
2. **Path convention**: source, specification, and script paths inside documents are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`); do not add a `../` prefix because the document resides in `docs/`.
3. **Terminology consistency**: use the glossary in `AGENTS.md` and `ARCHITECTURE.md` §0 (`ModelDef`, `Model`, `Registry`, `Env`, `Layer`, `Method`, `Call`, `Store`); explicitly distinguish "Odoo Python" from "jodoo" when comparing with Odoo.
4. **Invariants first**: documents must not conflict with the 36 core invariants in `AGENTS.md` §3; known boundaries in §5 must be reported faithfully, and unimplemented capabilities must never be written as verified.
5. **Position identification**: describe source state only as "consistent with the current implementation" plus file paths/line numbers; do not record HEAD commit hashes; historical traces are not rewritten in bulk when documents are updated.
6. **Verification gate**: after any production code change, run `./run-tests.sh` and require all tests to pass; new behavior must first be written as scenarios in `features/*.feature` (or addon `addons/<name>/tests/features/*.feature`), then implemented as Java test cases through the TDD loop and registered in `TestSuite.CLASSES` or declared in the addon `manifest.toml` `[tests]`.

## 6. Verification Entry Point

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```
