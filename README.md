# jodoo

**A pure JDK 17, zero-dependency dynamic Odoo core prototype**: no generated model Java classes, no Python execution. It runs Odoo-style core semantics on the JVM using "metadata + ordered function-layer chains + generation-immutable `Registry`".

Fundamental difference from Odoo: Odoo synthesizes a Python `class` via `MetaModel.type()` during registry loading (method resolution relies on MRO and `super()`); jodoo composes each module's declarative contribution `ModelDef` into an immutable `Model` metadata object, stores records in a generic `(model, id) → Map<String, Object>` map in `Store`, and organizes methods as `Method` first-class function layers with `Call.invokeSuper`. See [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md).

## 1. Design Constraints

- **No model class generation**: no ClassLoader, no bytecode generation, no per-model DDL; a model change only composes and atomically publishes a new `Registry` generation.
- **Generation isolation**: an `Env` is pinned to a single `Registry` generation; `RegistryManager` publishes new generations through an `AtomicReference<Registry>`, and in-flight `Env` instances continue to execute against the old view.
- **Zero third-party dependencies**: only `java.*` and `com.sun.net.httpserver`; the test framework is also implemented with native JDK facilities.
- **Separation of specification and verification**: `features/*.feature` are pure Gherkin behavioral specifications (neither parsed nor executed); verification is performed exclusively by `TestRunner` executing Java test cases.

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
```

Current baseline: **462 PASS / 0 FAIL** (81 production classes, 22 `.feature` specifications, 51 registered test classes). No `main` demonstration or self-check entry points are placed under `src/`; verification is unified through `TestRunner`.

### Startup Entry Point

```bash
./run-server.sh                                                  # Compile src + start http and cron roles (jodoo.properties if present)
./run-server.sh --config jodoo.properties.example --set server.port=8069
./run-server.sh --check                                          # Print effective configuration and roles, then exit
./run-server.sh --no-compile --help                              # Skip javac and show options
```

`run-server.sh` compiles `src/` and `host/*.java` into `out/` and launches `jodoo.host.JodooServerMain`. The host-side launcher lives outside `src/` (production `src/` ships no `main`), composes `RegistryManager.withResModels(WorkerDefs.defs())` (meta-model, IR, Odoo base `res.*`, and worker models), resolves `JodooConfig`, and starts both roles through `WorkerSupervisor`. A JVM shutdown hook drains HTTP requests and cron jobs on `SIGINT`/`SIGTERM`. `--set key=value` maps to `-D` system properties (highest precedence). Endpoints: `/jsonrpc`, `/admin`, `/health`, `/health/live`, `/health/ready`. Copy `jodoo.properties.example` to `jodoo.properties` for a 28-key starting point (`worker.ownerId` defaults to a generated UUID).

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

`RpcServer(manager, store[, modules][, metaModels, irModels, resModels])` provides pure JDK HTTP endpoints `/jsonrpc`, `/admin`, and `/health`; the host calls `start(port)` and the server ships no `main`. Meta-model, IR, Odoo base `res.*`, and worker models are all opt-in (`RegistryManager.withMetaModels` / `withIrModels` / `withResModels` / `withWorkerModels`), with the enablement dependency `metaModels → irModels → resModels`.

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
| [AGENTS.md](./AGENTS.md) | Agent operating contract: class map, 22 core invariants, test plan, BDD/TDD loop, modularization boundaries |
| `features/` | 22 Gherkin behavioral specifications (pure specifications) |
| `src/jodoo/core/` | Production implementation, partitioned into `meta/`, `orm/`, `runtime/`, `module/`, `ir/`, `res/`, `http/`, `worker/`, `config/` |
| `test/jodoo/core/` | Zero-dependency test framework, 1:1 feature scenario tests under `bdd/`, and mirrored subsystem unit tests |
| `run-tests.sh` | Single verification entry point |
| `run-server.sh` | Server startup entry script (compiles `src/` and `host/*.java` into `out/`, launches `jodoo.host.JodooServerMain`) |
| `host/JodooServerMain.java`, `host/FileStore.java` | Host-side `main` composing `JodooConfig`, `RpcServer`, `WorkerSupervisor`, `RegistrySync`, and optional shared file store |
| `jodoo.properties.example` | Sample UTF-8 startup configuration copied to `jodoo.properties` |

## 4. Implemented Capabilities Overview

- **Declarations and inheritance**: `_name` / `_inherit` (in-place extension, prototype, multiple-parent mixin) / `_inherits` (proxy fields and create/write pass-through), `AbstractModel` mixins, `_rec_name` / `_rec_names_search`.
- **ORM and expressions**: `Env` CRUD with undo-log transactions, `Query` Domain/order/offset/limit, `Expr` DSL computed fields with rank topological settlement, constraints, `ondelete` propagation, `ReadGroup` aggregation, `ir.model.data` external identifiers.
- **Dynamic evolution and meta-model**: bidirectional isomorphism between `ir.model` / `ir.model.fields` / `ir.model.constraint` and `ModelDef`, record-driven schema evolution; `Expr` compute rules can be rewritten online; Java method layers come only from `baseDefs` or in-process `addMethod`.
- **Modules and infrastructure**: `ModuleManifest`/`ModuleGraph` lifecycle, `ir.ui.view`/`ir.ui.menu`/`ir.actions*`, `ir.module*` catalog synchronization, the full Odoo base `res.*` family, connection pool, and DDL-free `JdbcStore`.
- **Two worker roles and concurrency**: `http` bounded admission, probes, and graceful drain with optional `directDispatch` high-throughput mode; `cron` multi-instance `WorkerPool` over a durable `jodoo.job` queue with lease-epoch fencing, backoff, dead-lettering, global per-kind slots, and `ir.cron` scheduling; lock-free `MemoryStore`; `/admin worker_roles` and `WorkerSupervisor` lifecycle coordination.
- **Startup configuration**: `JodooConfig` UTF-8 `.properties` loader for server, worker, and registry sync settings with strict 29-key validation and deterministic `defaults → file → environment → system properties` precedence; `./run-server.sh` host entry point with `--store-dir` shared file store and `--jdbc-url` shared JDBC store.
- **Cross-VM registry sync**: `RegistrySync` + `RegistryJournal` + `DeclarativeModelDefCodec` propagate declarative `ModelDef` snapshots across VMs sharing one `Store`, align global generations with `RegistryManager.applySynced`, preserve `Env` generation pinning, resolve concurrent local mutations by snapshot merge, and expose `/admin registry_sync_status` / `registry_sync_now`; `PgRegistrySignal` adds optional PostgreSQL `LISTEN/NOTIFY` wakeups on top of the poll fallback.

## 5. Boundaries and Next Steps

Known semantic boundaries (no ACL/record rules, no Python translator, method bodies cannot be defined by the meta-model or JSON, limited scope of cross-model dot-path dependency triggering, etc.) are listed in full in [AGENTS.md §5](./AGENTS.md); performance measurements and the optimization route are in [docs/ARCHITECTURE.md §3](./docs/ARCHITECTURE.md). Documentation set construction and the planned mechanism documents are in [docs/README.md](./docs/README.md); prioritized evolution recommendations are in [docs/ROADMAP.md](./docs/ROADMAP.md).
