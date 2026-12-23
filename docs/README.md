# jodoo Documentation Set

`docs/` holds jodoo's **internal technical design documents**: mechanism explanations, architecture decisions, performance analysis, and the evolution route. This file is the sole index of the documentation set; project positioning, invariants, and development workflow remain authoritative in `AGENTS.md` at the repository root.

## 1. Division of Responsibilities

| Path | Nature | Responsibility |
| :--- | :--- | :--- |
| `AGENTS.md` | Operating contract | Project positioning, production class map, 22 core invariants, test plan, BDD/TDD loop, modularization boundaries |
| `docs/` | Technical documentation set | In-depth explanations of implemented mechanisms, semantic comparison with Odoo, performance magnitudes, and optimization routes |
| `features/*.feature` | Pure behavioral specifications | Observable behavior in Gherkin; neither parsed nor executed |
| `src/jodoo/core/` | Implementation | Pure JDK 17, zero-dependency runtime |
| `test/jodoo/core/` | Verification | Zero-dependency JUnit-style framework plus 1:1 feature-split BDD cases and mirrored subsystem unit tests |

Relationship between the documentation set, code, and specifications: **documents explain "why it is designed this way and how it actually runs"; they neither replace the invariants in `AGENTS.md` nor substitute for `.feature` and Java test cases as acceptance evidence.**

## 2. Documented

| Document | Topic | Status |
| :--- | :--- | :--- |
| [ARCHITECTURE.md](./ARCHITECTURE.md) | Runtime form of dynamic models (metadata object vs Odoo `type()`-generated class), six stages of `Registry.compose`, generation publishing; method-layer chains and `Call.invokeSuper`; complexity model, microbenchmark measurements, hotspot attribution, and optimization route; §6 immutable builder pattern across the six configuration and metadata value objects | Written |
| [ROADMAP.md](./ROADMAP.md) | Evolution recommendations and priority route: performance (R1–R5), semantic gaps (R6–R10), engineering (R11–R12), explicitly rejected directions, staged gates, and evidence index | Written (recommendation list, not verified capabilities) |
| [ORM-SEMANTICS.md](./ORM-SEMANTICS.md) | `Env` transactions and undo log, `Expr`/`Domain` evaluation, rank-ordered compute settlement, constraints, `ondelete` propagation, `_inherits` proxy reads/writes, `XmlIds` | Written |
| [META-MODEL.md](./META-MODEL.md) | `ir.model*` declarative isomorphism, codec round-trip, idempotent `sync`, record-driven evolution, `define_model`/`reload`, and the Java method-layer boundary | Written |
| [MODULE-LIFECYCLE.md](./MODULE-LIFECYCLE.md) | `ModuleManifest`/`ModuleGraph` topology, register/install/upgrade/uninstall with atomic generation publishing, and `ir.module*` catalog synchronization | Written |
| [IR-AND-RES.md](./IR-AND-RES.md) | `ir.ui.view` xpath inheritance, `ir.ui.menu` tree, `ir.actions*` descriptors, `ir.attachment` content-derived metadata and deduplication, Odoo base `res.*` declarations, and service-coordinated derived fields | Written |
| [SERVER-AND-WORKER.md](./SERVER-AND-WORKER.md) | Bounded HTTP server (`ServerConfig`, `JodooServer`, admission gates, graceful drain), durable job queue (`JobQueue`, lease epochs, backoff/dead-letter), `Worker` runner, `ir.cron` scheduling, and admin surface | Written |
| [CONFIGURATION.md](./CONFIGURATION.md) | UTF-8 `.properties` startup loading (`JodooConfig`), 29-key schema, precedence `defaults → file → JODOO_* env → -D system properties`, strict validation, usage, and boundaries | Written |
| [CONCURRENCY-AND-SCALING.md](./CONCURRENCY-AND-SCALING.md) | Two worker roles (`http` and `cron`), `WorkerSupervisor`, multi-instance `WorkerPool`, lock-free `MemoryStore`, direct-dispatch high-throughput mode, and measured RPS | Written |
| [REGISTRY-SYNC.md](./REGISTRY-SYNC.md) | Cross-VM registry generation synchronization: declarative codec, `jodoo.registry_log` journal, `RegistrySignal` / `PgRegistrySignal` PostgreSQL wakeup, `RegistrySync` publish/catch-up/conflict protocol, `/admin` actions, and `--store-dir` / `--jdbc-url` host deployment | Written |
| [ACCESS-CONTROL.md](./ACCESS-CONTROL.md) | Three-layer access control: `ir.model.access` model rights, `FieldDef.groups` / `ir.model.fields.groups` field visibility, `ir.rule` record rules with global AND / group OR combination, `AccessControl` SPI, `Env.sudo()`, and JSON-RPC caller identity | Written |

## 3. Planned Documents (Not Yet Written)

None. All mechanism documents originally planned here are now written and registered in §2. Future documentation work is tracked as recommendation R12 in [ROADMAP.md](./ROADMAP.md); **planned or recommended items do not imply implemented or verified capabilities**.

## 4. Reading Paths

1. **First contact**: `AGENTS.md` §1–§3 (verification entry point, class map, invariants) → §2 of this file (documentation index) → `docs/ARCHITECTURE.md`.
2. **Runtime and method inheritance**: `docs/ARCHITECTURE.md` §1–§2, alongside `test/jodoo/core/test/InheritanceTest.java`, `MixinTest.java`, and `EvolutionTest.java`.
3. **Performance and bottlenecks**: `docs/ARCHITECTURE.md` §3, alongside `MemoryStore.java`, `Env.java`, and `Query.java`.
4. **Preparing a code change**: `AGENTS.md` §4.1 (BDD/TDD loop and commit gate) → `features/*.feature` → the corresponding `*BddTest`.
5. **Evolution recommendations**: `docs/ROADMAP.md` §1 overview → §2–§4 categorized recommendations → §6 staged gates (all items are recommendations, not implemented capabilities).
6. **Mechanism deep dive**: `docs/ORM-SEMANTICS.md` (runtime execution) → `docs/META-MODEL.md` (declarative evolution) → `docs/MODULE-LIFECYCLE.md` (module catalog) and `docs/IR-AND-RES.md` (IR and base `res.*`).
7. **Server and background work**: `docs/SERVER-AND-WORKER.md` §2 (HTTP admission and drain) → §3 (durable job state machine and cron) → `features/server_worker.feature` and `ServerWorkerBddTest.java`.
8. **Startup configuration**: `docs/CONFIGURATION.md` §2 (precedence) → §3 (29-key reference) → §5 (usage), alongside `features/configuration.feature` and `ConfigTest.java`.
9. **Worker roles and throughput**: `docs/CONCURRENCY-AND-SCALING.md` §1 (`http`/`cron` roles and `WorkerSupervisor`) → §2 (lock-free store) → §3–§4 (direct dispatch and measured RPS), alongside `features/worker_roles.feature`, `features/concurrency_scaling.feature`, `WorkerPoolTest.java`, and `ConcurrencyTest.java`.
10. **Construction convention**: `docs/ARCHITECTURE.md` §6 (immutable builder pattern: two families, lifecycle, `toBuilder` copy-with, validation boundaries) → `docs/CONFIGURATION.md` §4 (builder delegation) → `src/jodoo/core/worker/WorkerConfig.java`, `src/jodoo/core/ModelDef.java`.
11. **Multi-VM registry sync**: `docs/REGISTRY-SYNC.md` §1 (Odoo DB signaling comparison) → §2 (codec, journal, signal bus, coordinator) → §3 (protocol properties and conflicts) → §4 (PostgreSQL `--jdbc-url` + `pg_notify` and `--store-dir` deployment), alongside `features/registry_sync.feature`, `RegistrySyncBddTest.java`, `RegistrySyncTest.java`, and `PgRegistrySignalTest.java`.
12. **Access control**: `docs/ACCESS-CONTROL.md` §1 (SPI and `Env` identity views) → §2–§4 (model, field and record layers) → §5 (JSON-RPC caller uid) → §6 (boundaries), alongside `features/access_control.feature`, `AccessControlBddTest.java`, and `AclServiceTest.java`.

## 5. Authoring Conventions

1. **Evidence standard**: mechanism descriptions must correspond to the actual implementation in `src/jodoo/core/` and cite file paths and line numbers; performance numbers must state the environment, model scale, and "one-off microbenchmark" qualification, never presenting a single measurement as a production commitment.
2. **Path convention**: source, specification, and script paths inside documents are relative to the repository root `jodoo/` (the directory containing `run-tests.sh`); do not add a `../` prefix because the document resides in `docs/`.
3. **Terminology consistency**: use the glossary in `AGENTS.md` and `ARCHITECTURE.md` §0 (`ModelDef`, `Model`, `Registry`, `Env`, `Layer`, `Method`, `Call`, `Store`); explicitly distinguish "Odoo Python" from "jodoo" when comparing with Odoo.
4. **Invariants first**: documents must not conflict with the 22 core invariants in `AGENTS.md` §3; known boundaries in §5 must be reported faithfully, and unimplemented capabilities must never be written as verified.
5. **Position identification**: describe source state only as "consistent with the current implementation" plus file paths/line numbers; do not record HEAD commit hashes; historical traces are not rewritten in bulk when documents are updated.
6. **Verification gate**: after any production code change, run `./run-tests.sh` and require all tests to pass; new behavior must first be written as scenarios in `features/*.feature`, then implemented as Java test cases through the TDD loop and registered in `TestSuite.CLASSES`.

## 6. Verification Entry Point

```bash
cd /Users/jeffery/Downloads/rust-odoo/jodoo
./run-tests.sh
```
